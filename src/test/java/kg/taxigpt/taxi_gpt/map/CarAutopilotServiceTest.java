package kg.taxigpt.taxi_gpt.map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

// Таймер в тесте выключен: tick(now) вызываем сами
@SpringBootTest(properties = "taxigpt.autopilot.enabled=false")
@RecordApplicationEvents
@Transactional
class CarAutopilotServiceTest {

    private static final Point FROM = new Point(42.8745, 74.6125);
    private static final Point TO = new Point(42.8770, 74.6125);
    private static final Point STOP = new Point(42.8758, 74.6125);
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 16, 12, 0, 0);

    @Autowired
    CarAutopilotService autopilot;
    @Autowired
    RoadRouteService roadRoute;
    @Autowired
    OrderService orderService;
    @Autowired
    UserService userService;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationEvents appEvents;
    @Autowired
    DemoRuntimeGate demoRuntimeGate;
    // чтобы в одном тесте сделать путь недоступным

    long driverId;
    long clientId;

    @BeforeEach
    void setUp() {
        demoRuntimeGate.disable();
        autopilot.clear();
        long n = System.nanoTime();
        // ПОДПРАВЬ при необходимости под свою сигнатуру register:
        clientId = userService.register("b6c" + n, "pass1234", Role.CLIENT, "Клиент B6");
        driverId = userService.register("b6d" + n, "pass1234", Role.DRIVER, "Водитель B6");
        jdbc.update("UPDATE drivers SET is_busy = true, lat = ?, lon = ? WHERE user_id = ?",
                42.8700, 74.6000, driverId);
    }

    // ---- помощники ----

    private long newOrder(List<Point> stops) {
        long orderId = orderService.createOrder(clientId, OrderType.PASSENGER, FROM, TO, stops);
        orderService.setDriver(orderId, driverId);
        return orderId;
    }

    private void status(long orderId, OrderStatus s) {
        jdbc.update("UPDATE orders SET status = '" + s.name() + "' WHERE id = ?", orderId);
        jdbc.update("INSERT INTO order_status_history (order_id, status, changed_at) VALUES (?, '"
                + s.name() + "', ?)", orderId, java.time.LocalDateTime.now());
    }

    private Point pos() {
        return jdbc.queryForObject("SELECT lat, lon FROM drivers WHERE user_id = ?",
                (rs, i) -> new Point(rs.getDouble("lat"), rs.getDouble("lon")), driverId);
    }

    private static double dist(Point a, Point b) {
        double r = 6371000;
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat()))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }

    private void assertOnRoad(Point p) {
        assertTrue(roadRoute.snapToRoad(p.lat(), p.lon()).shiftMeters() < 1.0,
                "точка не на дороге: " + p);
    }

    private long arrivedCount(ArrivalKind kind) {
        return appEvents.stream(CarArrivedEvent.class).filter(e -> e.kind() == kind).count();
    }

    // ---- тесты ----

    @Test
    void firstTickPutsDriverOnRoadAndCreatesMovementToPickup() {
        long orderId = newOrder(List.of());
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);

        autopilot.tick(T0);

        var st = autopilot.state(driverId).orElseThrow();
        assertEquals(orderId, st.orderId());
        assertEquals(ArrivalKind.PICKUP, st.targetKind());
        assertFalse(st.arrived());
        assertTrue(st.remainingMeters() > 0);
        assertOnRoad(pos());
        assertTrue(dist(pos(), new Point(42.8700, 74.6000)) < 500, "стартовая точка должна быть рядом");
    }

    @Test
    void driverApproachesPickupAndTraveledNeverDecreases() {
        long orderId = newOrder(List.of());
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);

        autopilot.tick(T0);
        double firstDist = dist(pos(), FROM);
        double prevRemaining = autopilot.state(driverId).orElseThrow().remainingMeters();
        double prevProgress = 0;

        for (int sec = 15; sec <= 90; sec += 15) {
            autopilot.tick(T0.plusSeconds(sec));
            var st = autopilot.state(driverId).orElseThrow();
            assertTrue(st.remainingMeters() <= prevRemaining + 1e-6, "осталось не должно расти");
            assertTrue(st.progress() >= prevProgress - 1e-9, "пройденное не должно убывать");
            assertTrue(st.progress() >= 0 && st.progress() <= 1);
            if (!st.arrived()) {
                assertOnRoad(pos());
            }
            prevRemaining = st.remainingMeters();
            prevProgress = st.progress();
        }
        assertTrue(dist(pos(), FROM) < firstDist, "водитель должен приблизиться к точке отправления");
    }

    @Test
    void arrivalAtPickupPublishesEventExactlyOnce() {
        long orderId = newOrder(List.of());
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);

        autopilot.tick(T0);
        autopilot.tick(T0.plusHours(5));
        autopilot.tick(T0.plusHours(6));
        autopilot.tick(T0.plusHours(7));

        assertTrue(dist(pos(), FROM) < 1.0, "водитель должен стоять в точке отправления");
        assertEquals(1, arrivedCount(ArrivalKind.PICKUP));
        assertTrue(appEvents.stream(CarArrivedEvent.class)
                .anyMatch(e -> e.driverId() == driverId && e.orderId() == orderId));
        var st = autopilot.state(driverId).orElseThrow();
        assertTrue(st.arrived());
        assertEquals(0.0, st.remainingMeters(), 1e-9);
        assertEquals(1.0, st.progress(), 1e-9);
    }

    @Test
    void targetChangesStopThenWaitingThenDestination() {
        long orderId = newOrder(List.of(STOP));
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);
        autopilot.tick(T0);
        autopilot.tick(T0.plusHours(5));
        assertEquals(1, arrivedCount(ArrivalKind.PICKUP));

        // клиент в машине: цель становится остановкой
        status(orderId, OrderStatus.IN_PROGRESS);
        autopilot.tick(T0.plusHours(5).plusSeconds(1));
        var st = autopilot.state(driverId).orElseThrow();
        assertEquals(ArrivalKind.STOP, st.targetKind());
        assertFalse(st.arrived());

        autopilot.tick(T0.plusHours(10));
        assertEquals(1, arrivedCount(ArrivalKind.STOP));
        assertTrue(dist(pos(), STOP) < 1.0);

        // ожидание на остановке: позиция не меняется
        status(orderId, OrderStatus.WAITING_AT_STOP);
        Point before = pos();
        autopilot.tick(T0.plusHours(11));
        autopilot.tick(T0.plusHours(12));
        assertEquals(before.lat(), pos().lat(), 1e-12);
        assertEquals(before.lon(), pos().lon(), 1e-12);

        // едем дальше: цель становится назначением
        status(orderId, OrderStatus.IN_PROGRESS);
        autopilot.tick(T0.plusHours(13));
        assertEquals(ArrivalKind.DESTINATION, autopilot.state(driverId).orElseThrow().targetKind());

        autopilot.tick(T0.plusHours(20));
        autopilot.tick(T0.plusHours(21));
        assertEquals(1, arrivedCount(ArrivalKind.DESTINATION));
        assertTrue(dist(pos(), TO) < 1.0);
    }

    @Test
    void withoutStopsGoesStraightToDestination() {
        long orderId = newOrder(List.of());
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);
        autopilot.tick(T0);
        autopilot.tick(T0.plusHours(5));
        status(orderId, OrderStatus.IN_PROGRESS);
        autopilot.tick(T0.plusHours(5).plusSeconds(1));
        assertEquals(ArrivalKind.DESTINATION, autopilot.state(driverId).orElseThrow().targetKind());
    }

    @Test
    void demoGateStopsOnlyMarkedOrdersAndRealTripKeepsMoving() {
        long demoClient = userService.register("b6dc" + System.nanoTime(), "pass1234", Role.CLIENT, "DEMO client");
        long demoDriver = userService.register("b6dd" + System.nanoTime(), "pass1234", Role.DRIVER, "DEMO driver");
        jdbc.update("UPDATE users SET is_demo=true WHERE id IN (?,?)", demoClient, demoDriver);
        jdbc.update("UPDATE drivers SET is_busy=true,lat=?,lon=? WHERE user_id=?", 42.8700, 74.6000, demoDriver);

        long realOrder = newOrder(List.of());
        status(realOrder, OrderStatus.DRIVER_EN_ROUTE);
        demoRuntimeGate.enable();
        long demoOrder = orderService.createOrder(demoClient, OrderType.PASSENGER, FROM, TO, List.of());
        orderService.setDriver(demoOrder, demoDriver);
        status(demoOrder, OrderStatus.DRIVER_EN_ROUTE);
        assertEquals(true, jdbc.queryForObject("SELECT is_demo FROM orders WHERE id=?", Boolean.class, demoOrder));
        demoRuntimeGate.disable();

        autopilot.tick(T0);
        assertTrue(autopilot.state(driverId).isPresent(), "реальная поездка работает при DEMO OFF");
        assertTrue(autopilot.state(demoDriver).isEmpty(), "DEMO-поездка не обрабатывается при DEMO OFF");

        demoRuntimeGate.enable();
        autopilot.tick(T0.plusSeconds(1));
        assertTrue(autopilot.state(demoDriver).isPresent(), "DEMO-поездка обрабатывается при DEMO ON");

        demoRuntimeGate.disable();
        autopilot.clearDemoMovements();
        assertTrue(autopilot.state(demoDriver).isEmpty(), "при выключении очищается DEMO-состояние движения");
        assertTrue(autopilot.state(driverId).isPresent(), "состояние реальной поездки сохранено");
    }

    @Test
    void completedOrderRemovesMovement() {
        long orderId = newOrder(List.of());
        status(orderId, OrderStatus.DRIVER_EN_ROUTE);
        autopilot.tick(T0);
        assertTrue(autopilot.state(driverId).isPresent());

        // ПОДПРАВЬ имя статуса, если у тебя завершённый заказ называется иначе
        status(orderId, OrderStatus.COMPLETED);
        autopilot.tick(T0.plusSeconds(5));
        assertTrue(autopilot.state(driverId).isEmpty());
    }

}
