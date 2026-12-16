package kg.taxigpt.taxi_gpt.client;

import kg.taxigpt.taxi_gpt.core.EventService;
import kg.taxigpt.taxi_gpt.core.EventType;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import kg.taxigpt.taxi_gpt.rating.DispatchService;
import kg.taxigpt.taxi_gpt.rating.DriverRatingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Клиентская часть заказа: создание, оценка цены, отмена, отзыв, история, живой вид. */
@Service
public class ClientOrderService {

    /** Оценка поездки без создания заказа. */
    public record PriceEstimate(double distanceKm, BigDecimal price) {}

    /** Строка истории заказов клиента. */
    public record ClientOrderRow(long orderId, OrderType type, OrderStatus status, String statusText,
                                 BigDecimal price, LocalDateTime createdAt, Integer stars) {}

    /** Всё для страницы клиента. */
    public record OrderLiveView(long orderId, OrderStatus status, String statusText, BigDecimal price,
                                Long driverId, String driverName, Integer driverRating,
                                Double driverLat, Double driverLon,
                                Point from, Point to, List<Point> stops,
                                String driverVehicle, String driverSelectionReason) {}

    // Активные статусы заказа
    private static final Set<OrderStatus> ACTIVE = EnumSet.of(
            OrderStatus.SEARCHING, OrderStatus.OFFERED, OrderStatus.DRIVER_EN_ROUTE,
            OrderStatus.IN_PROGRESS, OrderStatus.WAITING_AT_STOP);

    private static final int MAX_STOPS = 3;

    private final JdbcTemplate jdbc;
    private final OrderService orderService;
    private final SettingsService settingsService;
    private final EventService eventService;
    private final RoadRouteService roadRouteService;
    private final PriceService priceService;
    private final DispatchService dispatchService;
    private final DriverRatingService driverRatingService;
    private final kg.taxigpt.taxi_gpt.core.DemoSelectionService demoSelectionService;

    public ClientOrderService(JdbcTemplate jdbc, OrderService orderService, SettingsService settingsService,
                              EventService eventService, RoadRouteService roadRouteService,
                              PriceService priceService, DispatchService dispatchService,
                              DriverRatingService driverRatingService,
                              kg.taxigpt.taxi_gpt.core.DemoSelectionService demoSelectionService) {
        this.jdbc = jdbc;
        this.orderService = orderService;
        this.settingsService = settingsService;
        this.eventService = eventService;
        this.roadRouteService = roadRouteService;
        this.priceService = priceService;
        this.dispatchService = dispatchService;
        this.driverRatingService = driverRatingService;
        this.demoSelectionService = demoSelectionService;
    }

    // ---------- создание заказа ----------

    @Transactional
    public long createClientOrder(long clientId, OrderType type, Point pointA, Point pointB, List<Point> stops) {
        // Пользователь должен быть клиентом
        List<String> roles = jdbc.query("SELECT role FROM users WHERE id = ?",
                (rs, i) -> rs.getString(1), clientId);
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("Пользователь не найден");
        }
        if (!"CLIENT".equals(roles.get(0))) {
            throw new IllegalArgumentException("Заказывать может только клиент");
        }
        // Только один активный заказ
        if (activeOrderId(clientId).isPresent()) {
            throw new IllegalStateException("У вас уже есть активный заказ");
        }
        List<Point> stopList = stops == null ? List.of() : stops;
        if (stopList.size() > MAX_STOPS) {
            throw new IllegalArgumentException("Остановок не может быть больше " + MAX_STOPS);
        }
        // Привязка к дорогам и проверка пути
        List<Point> route = snapRoute(pointA, stopList, pointB);
        Point snappedA = route.get(0);
        Point snappedB = route.get(route.size() - 1);
        List<Point> snappedStops = new ArrayList<>(route.subList(1, route.size() - 1));

        long orderId = orderService.createOrder(clientId, type, snappedA, snappedB, snappedStops);
        eventService.log(EventType.ORDER_CREATED, orderId, null, clientId, "Заказ №" + orderId + " создан");
        dispatchService.startDispatch(orderId);
        return orderId;
    }

    // ---------- оценка цены ----------

    public PriceEstimate estimate(Point pointA, Point pointB, List<Point> stops) {
        List<Point> stopList = stops == null ? List.of() : stops;
        List<Point> route = snapRoute(pointA, stopList, pointB);
        double km = routeMeters(route) / 1000.0;
        BigDecimal perKm = new BigDecimal(String.valueOf(settingsService.getNumber("price_per_km")));
        // До целого сома (HALF_UP), затем два знака после запятой
        BigDecimal price = BigDecimal.valueOf(km).multiply(perKm)
                .setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.HALF_UP);
        return new PriceEstimate(km, price);
    }

    // ---------- отмена клиентом ----------

    @Transactional
    public void cancelByClient(long orderId) {
        Order order = getOrderOrThrow(orderId);
        if (!ACTIVE.contains(order.status())) {
            throw new IllegalStateException("Этот заказ нельзя отменить");
        }
        if (order.status() == OrderStatus.SEARCHING || order.status() == OrderStatus.OFFERED) {
            dispatchService.stopDispatch(orderId);
        }
        orderService.changeStatus(orderId, OrderStatus.CANCELLED_BY_CLIENT);
        // Водитель мог появиться или смениться: смотрим актуальный заказ
        Long driverId = getOrderOrThrow(orderId).driverId();
        if (driverId == null) {
            driverId = order.driverId();
        }
        if (driverId != null) {
            jdbc.update("UPDATE drivers SET is_busy = false WHERE user_id = ?", driverId);
        }
    }

    // ---------- отзыв ----------

    @Transactional
    public void submitReview(long orderId, int stars) {
        if (stars < 1 || stars > 5) {
            throw new IllegalArgumentException("Оценка должна быть от 1 до 5");
        }
        Order order = getOrderOrThrow(orderId);
        orderService.assertOrderRuntimeEnabled(orderId);
        if (order.status() != OrderStatus.COMPLETED) {
            throw new IllegalStateException("Оценить можно только завершённую поездку");
        }
        if (order.driverId() == null) {
            throw new IllegalStateException("У заказа нет водителя");
        }
        Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM reviews WHERE order_id = ?",
                Integer.class, orderId);
        if (already != null && already > 0) {
            throw new IllegalStateException("Отзыв уже оставлен");
        }
        long driverId = order.driverId();
        jdbc.update("INSERT INTO reviews(order_id, driver_id, client_id, stars, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                orderId, driverId, order.clientId(), stars, java.sql.Timestamp.valueOf(LocalDateTime.now()));
        int newRating = driverRatingService.applyStars(driverId, stars);
        eventService.log(EventType.RATING_CHANGED, orderId, driverId, order.clientId(),
                "Оценка " + stars + " звёзд, рейтинг водителя " + newRating);
    }

    // ---------- история и активный заказ ----------

    public List<ClientOrderRow> getClientOrders(long clientId) {
        return jdbc.query(
                "SELECT o.id, o.type, o.status, o.price, o.created_at, r.stars "
                        + "FROM orders o LEFT JOIN reviews r ON r.order_id = o.id "
                        + "WHERE o.client_id = ? ORDER BY o.created_at DESC, o.id DESC LIMIT 50",
                (rs, i) -> {
                    OrderStatus status = OrderStatus.valueOf(rs.getString("status"));
                    int stars = rs.getInt("stars");
                    Integer starsOrNull = rs.wasNull() ? null : stars;
                    return new ClientOrderRow(rs.getLong("id"), OrderType.valueOf(rs.getString("type")),
                            status, statusText(status), rs.getBigDecimal("price"),
                            rs.getTimestamp("created_at").toLocalDateTime(), starsOrNull);
                }, clientId);
    }

    public Optional<Long> activeOrderId(long clientId) {
        String statuses = ACTIVE.stream().map(s -> "'" + s.name() + "'").collect(Collectors.joining(","));
        List<Long> ids = jdbc.query(
                "SELECT id FROM orders WHERE client_id = ? AND status IN (" + statuses + ") "
                        + "ORDER BY id DESC LIMIT 1",
                (rs, i) -> rs.getLong(1), clientId);
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    // ---------- страница клиента ----------

    public OrderLiveView liveView(long orderId) {
        Order order = getOrderOrThrow(orderId);
        // Цена: итоговая, если записана, иначе расчёт
        BigDecimal price = order.price() != null ? order.price() : priceService.calculatePrice(orderId);

        List<Point> stops = jdbc.query("SELECT lat, lon FROM order_stops WHERE order_id = ? ORDER BY seq",
                (rs, i) -> new Point(rs.getDouble("lat"), rs.getDouble("lon")), orderId);

        Long driverId = order.driverId();
        String name = null;
        Integer rating = null;
        Double lat = null;
        Double lon = null;
        String vehicle = null;
        String selectionReason = null;
        if (driverId != null) {
            List<Object[]> rows = jdbc.query(
                    "SELECT u.login, u.name, u.is_demo, d.rating, d.lat, d.lon FROM drivers d JOIN users u ON u.id = d.user_id "
                            + "WHERE d.user_id = ?",
                    (rs, i) -> new Object[]{rs.getString("login"), rs.getString("name"),
                            rs.getBoolean("is_demo"), rs.getObject("rating"), rs.getObject("lat"), rs.getObject("lon")}, driverId);
            if (!rows.isEmpty()) {
                Object[] r = rows.get(0);
                name = (String) r[1];
                rating = r[3] == null ? null : ((Number) r[3]).intValue();
                lat = r[4] == null ? null : ((Number) r[4]).doubleValue();
                lon = r[5] == null ? null : ((Number) r[5]).doubleValue();
                if ((Boolean) r[2]) {
                    vehicle = kg.taxigpt.taxi_gpt.core.DemoFleetService.vehicleForLogin((String) r[0]);
                    selectionReason = demoSelectionService.selection(orderId, driverId)
                            .map(kg.taxigpt.taxi_gpt.core.DemoSelectionService.Selection::reason).orElse(null);
                }
            }
        }
        return new OrderLiveView(orderId, order.status(), statusText(order.status()), price,
                driverId, name, rating, lat, lon, order.from(), order.to(), stops, vehicle, selectionReason);
    }

    // ---------- вспомогательное ----------

    private Order getOrderOrThrow(long orderId) {
        return orderService.getOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Заказ не найден"));
    }

    /** Привязывает A, остановки и B к дорогам; проверяет, что путь между соседними точками есть. */
    private List<Point> snapRoute(Point a, List<Point> stops, Point b) {
        List<Point> raw = new ArrayList<>();
        raw.add(a);
        raw.addAll(stops);
        raw.add(b);
        List<Point> snapped = new ArrayList<>();
        for (Point p : raw) {
            snapped.add(roadRouteService.snapToRoad(p.lat(), p.lon()).point());
        }
        routeMeters(snapped); // бросит исключение, если пути нет
        return snapped;
    }

    /** Сумма расстояний по звеньям в метрах. */
    private double routeMeters(List<Point> route) {
        double sum = 0;
        for (int i = 0; i + 1 < route.size(); i++) {
            double d = roadRouteService.roadDistanceMeters(route.get(i), route.get(i + 1));
            if (Double.isNaN(d)) {
                throw new IllegalArgumentException("Нет пути между точками");
            }
            sum += d;
        }
        return sum;
    }

    private static String statusText(OrderStatus s) {
        return switch (s) {
            case SEARCHING -> "Ищем водителя";
            case OFFERED -> "Предлагаем заказ водителю";
            case DRIVER_EN_ROUTE -> "Водитель едет к вам";
            case IN_PROGRESS -> "Едем";
            case WAITING_AT_STOP -> "Ожидание на остановке";
            case COMPLETED -> "Поездка завершена";
            case CANCELLED_BY_CLIENT -> "Вы отменили заказ";
            case CANCELLED_BY_DRIVER -> "Водитель отменил заказ";
            case NO_DRIVER_FOUND -> "Водитель не найден";
            default -> s.name();
        };
    }
}
