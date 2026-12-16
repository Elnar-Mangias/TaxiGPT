package kg.taxigpt.taxi_gpt.map;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

/**
 * Автопилот: сам возит машину по дорогам к нужной точке.
 * Раз в секунду (в работающем приложении) вызывается tick().
 */
@Service
public class CarAutopilotService implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(CarAutopilotService.class);

    /** Состояние движения для показа на карте. progress от 0 до 1. */
    public record AutopilotState(long orderId, ArrivalKind targetKind, double remainingMeters,
                                 boolean arrived, double progress) {
    }

    /** Заказ с водителем, который сейчас интересен автопилоту. */
    private record ActiveOrder(long id, long driverId, String status, Point from, Point to) {
    }

    /** Одно движение: маршрут к конкретной цели. */
    private static final class Movement {
        final long orderId;
        final ArrivalKind kind;
        final Point target;
        final Route route;
        final LocalDateTime start;
        double traveled = 0;
        boolean arrived = false;

        Movement(long orderId, ArrivalKind kind, Point target, Route route, LocalDateTime start) {
            this.orderId = orderId;
            this.kind = kind;
            this.target = target;
            this.route = route;
            this.start = start;
        }
    }

    private static final String ACTIVE_ORDERS_SQL =
            "SELECT id, driver_id, status, from_lat, from_lon, to_lat, to_lon FROM orders "
                    + "WHERE driver_id IS NOT NULL "
                    + "AND status IN ('DRIVER_EN_ROUTE', 'IN_PROGRESS', 'WAITING_AT_STOP')";
    private static final String ACTIVE_REAL_ORDERS_SQL = ACTIVE_ORDERS_SQL + " AND is_demo=false";

    private final JdbcTemplate jdbc;
    private final RoadRouteService roads;
    private final CarMovementService cars;
    private final ApplicationEventPublisher events;
    private final ThreadPoolTaskScheduler scheduler;
    private final DemoRuntimeGate demoRuntimeGate;

    /** driverId -> текущее движение (потокобезопасная карта). */
    private final Map<Long, Movement> movements = new ConcurrentHashMap<>();

    /** Можно выключить таймер свойством taxigpt.autopilot.enabled=false (так делает тест). */
    @Value("${taxigpt.autopilot.enabled:true}")
    private boolean enabled;

    private volatile ScheduledFuture<?> future;

    public CarAutopilotService(JdbcTemplate jdbc,
                               RoadRouteService roads,
                               CarMovementService cars,
                               ApplicationEventPublisher events,
                               @Qualifier("dispatchScheduler") ThreadPoolTaskScheduler scheduler,
                               DemoRuntimeGate demoRuntimeGate) {
        this.jdbc = jdbc;
        this.roads = roads;
        this.cars = cars;
        this.events = events;
        this.scheduler = scheduler;
        this.demoRuntimeGate = demoRuntimeGate;
    }

    // ---------- Основная логика ----------

    /** Один шаг автопилота с текущим временем. */
    public void tick() {
        tick(LocalDateTime.now());
    }

    /** Один шаг автопилота; время задаётся снаружи (для тестов). */
    public synchronized void tick(LocalDateTime now) {
        String sql = demoRuntimeGate.isEnabled() ? ACTIVE_ORDERS_SQL : ACTIVE_REAL_ORDERS_SQL;
        List<ActiveOrder> orders = jdbc.query(sql, (rs, i) -> new ActiveOrder(
                rs.getLong("id"),
                rs.getLong("driver_id"),
                rs.getString("status"),
                new Point(rs.getDouble("from_lat"), rs.getDouble("from_lon")),
                new Point(rs.getDouble("to_lat"), rs.getDouble("to_lon"))));

        Set<Long> activeDrivers = new HashSet<>();
        for (ActiveOrder order : orders) {
            activeDrivers.add(order.driverId());
            try {
                handle(order, now);
            } catch (RuntimeException e) {
                log.warn("Автопилот: ошибка по заказу {}: {}", order.id(), e.toString());
            }
        }

        // Заказ закончился/отменён/не найден: движение этого водителя удаляем
        movements.keySet().removeIf(driverId -> !activeDrivers.contains(driverId));
    }

    private void handle(ActiveOrder order, LocalDateTime now) {
        if ("WAITING_AT_STOP".equals(order.status())) {
            return; // машина стоит, ничего не двигаем
        }

        ArrivalKind kind;
        Point target;
        if ("DRIVER_EN_ROUTE".equals(order.status())) {
            kind = ArrivalKind.PICKUP;
            target = order.from();
        } else { // IN_PROGRESS
            int visited = countWaitingEntries(order.id());
            Optional<Point> stop = findStop(order.id(), visited + 1);
            if (stop.isPresent()) {
                kind = ArrivalKind.STOP;
                target = stop.get();
            } else {
                kind = ArrivalKind.DESTINATION;
                target = order.to();
            }
        }

        long driverId = order.driverId();
        Movement m = movements.get(driverId);
        boolean sameTarget = m != null && m.orderId == order.id()
                && m.kind == kind && m.target.equals(target);

        if (!sameTarget) {
            Optional<Point> pos = driverPosition(driverId);
            if (pos.isEmpty()) {
                movements.remove(driverId);
                log.warn("Автопилот: у водителя {} нет позиции, заказ {} пропущен", driverId, order.id());
                return;
            }
            Optional<Route> route = roads.shortestPath(pos.get(), target);
            if (route.isEmpty()) {
                movements.remove(driverId);
                log.warn("Автопилот: нет пути для заказа {} (водитель {}), пропускаю", order.id(), driverId);
                return;
            }
            m = new Movement(order.id(), kind, target, route.get(), now);
            movements.put(driverId, m);
        }

        if (m.arrived) {
            return; // уже доехали и событие отправили: стоим
        }

        CarPosition cp = cars.positionAt(m.route, m.start, now);
        m.traveled = cp.traveledMeters();
        if (cp.arrived()) {
            m.arrived = true;
            writePosition(driverId, m.target); // точная позиция цели
            events.publishEvent(new CarArrivedEvent(driverId, order.id(), kind));
        } else {
            writePosition(driverId, cp.point());
        }
    }

    // ---------- Состояние и очистка ----------

    /** Состояние движения водителя; пусто, если движения нет. */
    public synchronized Optional<AutopilotState> state(long driverId) {
        Movement m = movements.get(driverId);
        if (m == null) {
            return Optional.empty();
        }
        double length = m.route.lengthM();
        double traveled = m.arrived ? length : Math.min(m.traveled, length);
        double remaining = m.arrived ? 0 : Math.max(0, length - traveled);
        double progress = m.arrived || length <= 0 ? 1 : Math.max(0, Math.min(1, traveled / length));
        return Optional.of(new AutopilotState(m.orderId, m.kind, remaining, m.arrived, progress));
    }

    /** Убрать все движения (для тестов). */
    public synchronized void clear() {
        movements.clear();
    }

    /** Clears only movement state for explicitly marked DEMO drivers. */
    public synchronized void clearDemoMovements() {
        jdbc.query("SELECT d.user_id FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.is_demo=true",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> movements.remove(rs.getLong(1)));
    }

    // ---------- Работа с базой ----------

    private int countWaitingEntries(long orderId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM order_status_history WHERE order_id = ? AND status = 'WAITING_AT_STOP'",
                Integer.class, orderId);
        return n == null ? 0 : n;
    }

    private Optional<Point> findStop(long orderId, int seq) {
        return jdbc.query("SELECT lat, lon FROM order_stops WHERE order_id = ? AND seq = ?",
                        (rs, i) -> new Point(rs.getDouble("lat"), rs.getDouble("lon")), orderId, seq)
                .stream().findFirst();
    }

    private Optional<Point> driverPosition(long driverId) {
        return jdbc.query("SELECT lat, lon FROM drivers WHERE user_id = ?", (rs, i) -> {
                    double lat = rs.getDouble("lat");
                    boolean noLat = rs.wasNull();
                    double lon = rs.getDouble("lon");
                    boolean noLon = rs.wasNull();
                    return (noLat || noLon) ? null : new Point(lat, lon);
                }, driverId)
                .stream().filter(Objects::nonNull).findFirst();
    }

    private void writePosition(long driverId, Point p) {
        jdbc.update("UPDATE drivers SET lat = ?, lon = ? WHERE user_id = ?", p.lat(), p.lon(), driverId);
    }

    // ---------- Таймер раз в секунду (только в работающем приложении) ----------

    private void safeTick() {
        try {
            tick();
        } catch (Throwable t) { // таймер не должен останавливаться
            log.error("Автопилот: ошибка в tick()", t);
        }
    }

    @Override
    public synchronized void start() {
        if (!enabled || future != null) {
            return;
        }
        future = scheduler.scheduleWithFixedDelay(this::safeTick, Duration.ofMillis(1000));
        log.info("Автопилот запущен (шаг 1 секунда)");
    }

    @Override
    public synchronized void stop() {
        ScheduledFuture<?> f = future;
        if (f != null) {
            f.cancel(false);
            future = null;
        }
    }

    @Override
    public boolean isRunning() {
        return future != null;
    }

    @Override
    public boolean isAutoStartup() {
        return enabled;
    }
}
