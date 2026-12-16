package kg.taxigpt.taxi_gpt.core;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private final JdbcTemplate jdbc;
    private final EventService events;
    private final DemoRuntimeGate demoRuntimeGate;

    // Старый конструктор оставлен, чтобы старый код и тесты не ломались
    public OrderService(JdbcTemplate jdbc) {
        this(jdbc, new EventService(jdbc), new DemoRuntimeGate());
    }

    public OrderService(JdbcTemplate jdbc, EventService events) {
        this(jdbc, events, new DemoRuntimeGate());
    }

    // Этим конструктором пользуется Spring
    @Autowired
    public OrderService(JdbcTemplate jdbc, EventService events, DemoRuntimeGate demoRuntimeGate) {
        this.jdbc = jdbc;
        this.events = events;
        this.demoRuntimeGate = demoRuntimeGate;
    }

    // Маппер строки orders -> Order
    private static final RowMapper<Order> ORDER_MAPPER = (rs, i) -> {
        long driver = rs.getLong("driver_id");
        Long driverId = rs.wasNull() ? null : driver;
        return new Order(
                rs.getLong("id"),
                rs.getLong("client_id"),
                driverId,
                OrderType.valueOf(rs.getString("type")),
                OrderStatus.valueOf(rs.getString("status")),
                new Point(rs.getDouble("from_lat"), rs.getDouble("from_lon")),
                new Point(rs.getDouble("to_lat"), rs.getDouble("to_lon")),
                rs.getBigDecimal("price"),
                rs.getTimestamp("created_at").toLocalDateTime()
        );
    };

    // Создать заказ в статусе SEARCHING, сохранить остановки и первую запись истории
    @Transactional
    public long createOrder(long clientId, OrderType type, Point from, Point to, List<Point> stops) {
        List<Boolean> demoClients = jdbc.query("SELECT is_demo FROM users WHERE id=?",
                (rs, i) -> rs.getBoolean(1), clientId);
        if (demoClients.isEmpty()) {
            throw new IllegalArgumentException("Нет клиента: " + clientId);
        }
        boolean isDemo = demoClients.get(0);
        if (isDemo) {
            return demoRuntimeGate.computeIfEnabled(() -> {
                        lockAndVerifyClientOrigin(clientId, true);
                        return insertOrder(clientId, type, from, to, stops, true);
                    })
                    .orElseThrow(() -> new IllegalStateException("DEMO выключен; заказ не создан"));
        }
        lockAndVerifyClientOrigin(clientId, false);
        return insertOrder(clientId, type, from, to, stops, false);
    }

    private void lockAndVerifyClientOrigin(long clientId, boolean expectedDemo) {
        List<Boolean> rows = jdbc.query("SELECT is_demo FROM users WHERE id=? FOR SHARE",
                (rs, i) -> rs.getBoolean(1), clientId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Нет клиента: " + clientId);
        }
        if (rows.get(0) != expectedDemo) {
            throw new IllegalStateException("Признак DEMO пользователя изменился; повтори создание заказа");
        }
    }

    private long insertOrder(long clientId, OrderType type, Point from, Point to, List<Point> stops,
                             boolean isDemo) {
        Long id = jdbc.queryForObject(
                "INSERT INTO orders (client_id, type, status, from_lat, from_lon, to_lat, to_lon, is_demo) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                clientId, type.name(), OrderStatus.SEARCHING.name(),
                from.lat(), from.lon(), to.lat(), to.lon(), isDemo);
        long orderId = id;

        // Остановки: seq с 1 по порядку списка
        if (stops != null) {
            int seq = 1;
            for (Point p : stops) {
                jdbc.update("INSERT INTO order_stops (order_id, seq, lat, lon) VALUES (?, ?, ?, ?)",
                        orderId, seq++, p.lat(), p.lon());
            }
        }

        insertHistory(orderId, OrderStatus.SEARCHING, LocalDateTime.now());
        return orderId;
    }

    public boolean isDemoOrder(long orderId) {
        List<Boolean> rows = jdbc.query("SELECT is_demo FROM orders WHERE id=?",
                (rs, i) -> rs.getBoolean(1), orderId);
        return !rows.isEmpty() && rows.get(0);
    }

    public boolean isRuntimeEnabled() {
        return demoRuntimeGate.isEnabled();
    }

    /** Rejects interactive changes to retained DEMO orders after DEMO has been turned off. */
    public void assertOrderRuntimeEnabled(long orderId) {
        if (isDemoOrder(orderId) && !demoRuntimeGate.isEnabled()) {
            throw new IllegalStateException("DEMO выключен; операция с демо-заказом недоступна");
        }
    }

    /** Rejects interactive changes to retained DEMO drivers after DEMO has been turned off. */
    public void assertDriverRuntimeEnabled(long driverId) {
        // TripService callers are transactional; the share lock keeps cleanup from deleting this
        // driver while an already-started driver operation is finishing.
        List<Boolean> rows = jdbc.query("SELECT is_demo FROM users WHERE id=? FOR SHARE",
                (rs, i) -> rs.getBoolean(1), driverId);
        if (!rows.isEmpty() && rows.get(0) && !demoRuntimeGate.isEnabled()) {
            throw new IllegalStateException("DEMO выключен; операция с демо-водителем недоступна");
        }
    }

    /** Prevents an offer from crossing the explicit DEMO/real data boundary. */
    public void assertOrderDriverOrigin(long orderId, long driverId) {
        List<Boolean[]> rows = jdbc.query("SELECT o.is_demo, u.is_demo FROM orders o "
                        + "JOIN users u ON u.id=? WHERE o.id=?",
                (rs, i) -> new Boolean[]{rs.getBoolean(1), rs.getBoolean(2)}, driverId, orderId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Заказ или водитель не найден");
        }
        boolean orderIsDemo = rows.get(0)[0];
        boolean driverIsDemo = rows.get(0)[1];
        if (orderIsDemo != driverIsDemo) {
            throw new IllegalStateException("Нельзя связывать DEMO и реальные поездки");
        }
        assertOrderRuntimeEnabled(orderId);
    }

    public List<Long> demoOrderIds() {
        return jdbc.query("SELECT id FROM orders WHERE is_demo=true",
                (rs, i) -> rs.getLong(1));
    }

    public boolean isDemoOffer(long offerId) {
        List<Boolean> rows = jdbc.query("SELECT o.is_demo FROM offers f JOIN orders o ON o.id=f.order_id WHERE f.id=?",
                (rs, i) -> rs.getBoolean(1), offerId);
        return !rows.isEmpty() && rows.get(0);
    }

    // Получить заказ или пусто
    public Optional<Order> getOrder(long orderId) {
        List<Order> list = jdbc.query("SELECT * FROM orders WHERE id = ?", ORDER_MAPPER, orderId);
        return list.stream().findFirst();
    }

    // Смена статуса с текущим временем
    @Transactional
    public void changeStatus(long orderId, OrderStatus newStatus) {
        changeStatus(orderId, newStatus, LocalDateTime.now());
    }

    // Смена статуса с указанным временем (для тестов и демо)
    @Transactional
    public void changeStatus(long orderId, OrderStatus newStatus, LocalDateTime at) {
        doChangeStatus(orderId, newStatus, at, true);
    }

    // Смена статуса БЕЗ записи в журнал событий (например, таймаут предложения)
    @Transactional
    public void changeStatusQuietly(long orderId, OrderStatus newStatus) {
        doChangeStatus(orderId, newStatus, LocalDateTime.now(), false);
    }

    // Общая логика: writeEvent = false значит в журнал ничего не пишем
    private void doChangeStatus(long orderId, OrderStatus newStatus, LocalDateTime at, boolean writeEvent) {
        assertOrderRuntimeEnabled(orderId);
        // Блокируем строку заказа и читаем текущий статус
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM orders WHERE id = ? FOR UPDATE", String.class, orderId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Нет заказа: " + orderId);
        }
        OrderStatus current = OrderStatus.valueOf(rows.get(0));

        if (!OrderStatusRules.canMove(current, newStatus)) {
            throw new IllegalStateException("Нельзя перейти из " + current + " в " + newStatus);
        }

        jdbc.update("UPDATE orders SET status = ? WHERE id = ?", newStatus.name(), orderId);
        insertHistory(orderId, newStatus, at);
        if (writeEvent) {
            logStatusEvent(orderId, current, newStatus, at);
        }
    }

    // Время ПОСЛЕДНЕГО входа в статус
    public Optional<LocalDateTime> getStatusTime(long orderId, OrderStatus status) {
        List<LocalDateTime> list = jdbc.query(
                "SELECT changed_at FROM order_status_history WHERE order_id = ? AND status = ? "
                        + "ORDER BY changed_at DESC, id DESC LIMIT 1",
                (rs, i) -> rs.getTimestamp("changed_at").toLocalDateTime(),
                orderId, status.name());
        return list.stream().findFirst();
    }

    // Вся история статусов, от старых к новым
    public List<Order.StatusEntry> getStatusHistory(long orderId) {
        return jdbc.query(
                "SELECT status, changed_at FROM order_status_history WHERE order_id = ? "
                        + "ORDER BY changed_at, id",
                (rs, i) -> new Order.StatusEntry(
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getTimestamp("changed_at").toLocalDateTime()),
                orderId);
    }

    // Записать водителя
    @Transactional
    public void setDriver(long orderId, long driverId) {
        assertOrderDriverOrigin(orderId, driverId);
        int n = jdbc.update("UPDATE orders SET driver_id = ? WHERE id = ?", driverId, orderId);
        if (n == 0) {
            throw new IllegalArgumentException("Нет заказа: " + orderId);
        }
    }

    // Записать цену
    @Transactional
    public void setPrice(long orderId, BigDecimal price) {
        assertOrderRuntimeEnabled(orderId);
        int n = jdbc.update("UPDATE orders SET price = ? WHERE id = ?", price, orderId);
        if (n == 0) {
            throw new IllegalArgumentException("Нет заказа: " + orderId);
        }
    }

    // Запись в историю статусов
    private void insertHistory(long orderId, OrderStatus status, LocalDateTime at) {
        jdbc.update("INSERT INTO order_status_history (order_id, status, changed_at) VALUES (?, ?, ?)",
                orderId, status.name(), Timestamp.valueOf(at));
    }
    // Какое событие писать при переходе статусов (null = ничего не пишем)
    private static EventType eventTypeFor(OrderStatus from, OrderStatus to) {
        return switch (to) {
            case SEARCHING -> from == OrderStatus.OFFERED ? EventType.OFFER_REJECTED : null;
            case OFFERED -> EventType.ORDER_OFFERED;
            case DRIVER_EN_ROUTE -> EventType.OFFER_ACCEPTED;
            case IN_PROGRESS -> from == OrderStatus.DRIVER_EN_ROUTE ? EventType.TRIP_STARTED : null;
            case WAITING_AT_STOP -> EventType.WAITING_STARTED;
            case COMPLETED -> EventType.TRIP_COMPLETED;
            case CANCELLED_BY_CLIENT -> EventType.ORDER_CANCELLED_BY_CLIENT;
            case CANCELLED_BY_DRIVER -> EventType.ORDER_CANCELLED_BY_DRIVER;
            case NO_DRIVER_FOUND -> EventType.ORDER_NO_DRIVER;
        };
    }

    // Текст события по-русски
    private static String eventText(long orderId, EventType type) {
        String what = switch (type) {
            case ORDER_OFFERED -> "предложен водителю";
            case OFFER_REJECTED -> "водитель отказался, снова ищем водителя";
            case OFFER_ACCEPTED -> "водитель едет к клиенту";
            case TRIP_STARTED -> "поездка началась";
            case WAITING_STARTED -> "ожидание на остановке";
            case TRIP_COMPLETED -> "поездка завершена";
            case ORDER_CANCELLED_BY_CLIENT -> "отменён клиентом";
            case ORDER_CANCELLED_BY_DRIVER -> "отменён водителем";
            case ORDER_NO_DRIVER -> "водитель не найден";
            default -> type.name();
        };
        return "Заказ №" + orderId + ": " + what;
    }

    // Запись в журнал после успешной смены статуса
    private void logStatusEvent(long orderId, OrderStatus from, OrderStatus to, LocalDateTime at) {
        EventType type = eventTypeFor(from, to);
        if (type == null) {
            return;
        }
        // Клиент и водитель берутся из заказа
        List<Long[]> rows = jdbc.query(
                "SELECT client_id, driver_id FROM orders WHERE id = ?",
                (rs, i) -> {
                    long client = rs.getLong("client_id");
                    long driver = rs.getLong("driver_id");
                    Long driverId = rs.wasNull() ? null : driver;
                    return new Long[]{client, driverId};
                },
                orderId);
        Long clientId = rows.isEmpty() ? null : rows.get(0)[0];
        Long driverId = rows.isEmpty() ? null : rows.get(0)[1];
        events.log(type, orderId, driverId, clientId, eventText(orderId, type), at);
    }}
