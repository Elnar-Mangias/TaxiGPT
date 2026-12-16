package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.client.ClientOrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.map.ArrivalKind;
import kg.taxigpt.taxi_gpt.map.CarArrivedEvent;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "taxigpt.demo.client.login=stage3-flow-client",
        "taxigpt.demo.client.password=stage3-flow-password",
        "taxigpt.demo.driver-response-delay-ms=50",
        "taxigpt.autopilot.enabled=false"
})
class DemoTripFlowIntegrationTest {

    private static final Point FROM = new Point(42.8745, 74.6125);
    private static final Point STOP = new Point(42.8758, 74.6125);
    private static final Point TO = new Point(42.8770, 74.6125);

    @Autowired DemoService demoService;
    @Autowired DemoRuntimeGate runtimeGate;
    @Autowired JdbcTemplate jdbc;
    @Autowired ClientOrderService clientOrders;
    @Autowired OrderService orders;
    @Autowired RoadRouteService roads;
    @Autowired ApplicationEventPublisher events;

    @BeforeEach
    void cleanAndEnableDemo() {
        demoService.disable();
        demoService.enable();
        assertTrue(runtimeGate.isEnabled());
    }

    @AfterEach
    void stopDemoAndRemoveDemoData() {
        demoService.disable();
        assertFalse(runtimeGate.isEnabled());
    }

    @Test
    void manualClientOrderUsesDispatcherAndTripServiceThroughStopToCompletion() throws Exception {
        long clientId = jdbc.queryForObject("SELECT id FROM users WHERE login='stage3-flow-client'", Long.class);
        Point pickup = jdbc.query("SELECT lat, lon FROM drivers d JOIN users u ON u.id=d.user_id "
                                + "WHERE u.is_demo=true AND u.role='DRIVER'",
                        (rs, row) -> new Point(rs.getDouble(1), rs.getDouble(2)))
                .stream()
                .min(Comparator.comparingDouble(point -> roads.roadDistanceMeters(point, FROM)))
                .orElseThrow();

        long orderId = clientOrders.createClientOrder(clientId, OrderType.PASSENGER, pickup, TO, List.of(STOP));
        jdbc.update("UPDATE order_stops SET wait_seconds=1 WHERE order_id=?", orderId);

        await(() -> status(orderId) == OrderStatus.DRIVER_EN_ROUTE, Duration.ofSeconds(8));
        Order assigned = orders.getOrder(orderId).orElseThrow();
        assertNotNull(assigned.driverId());
        ClientOrderService.OrderLiveView live = clientOrders.liveView(orderId);
        assertNotNull(live.driverVehicle());
        assertNotNull(live.driverSelectionReason());
        assertTrue(live.driverSelectionReason().contains("рейтин"));

        events.publishEvent(new CarArrivedEvent(assigned.driverId(), orderId, ArrivalKind.PICKUP));
        await(() -> status(orderId) == OrderStatus.IN_PROGRESS, Duration.ofSeconds(4));

        events.publishEvent(new CarArrivedEvent(assigned.driverId(), orderId, ArrivalKind.STOP));
        await(() -> status(orderId) == OrderStatus.WAITING_AT_STOP, Duration.ofSeconds(4));
        await(() -> status(orderId) == OrderStatus.IN_PROGRESS, Duration.ofSeconds(4));

        events.publishEvent(new CarArrivedEvent(assigned.driverId(), orderId, ArrivalKind.DESTINATION));
        await(() -> status(orderId) == OrderStatus.COMPLETED, Duration.ofSeconds(4));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM earnings WHERE order_id=? AND kind='RIDE'",
                Integer.class, orderId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM earnings WHERE order_id=? AND kind='COMMISSION'",
                Integer.class, orderId));
        assertFalse(jdbc.queryForObject("SELECT is_busy FROM drivers WHERE user_id=?", Boolean.class,
                assigned.driverId()));
    }

    private OrderStatus status(long orderId) {
        return orders.getOrder(orderId).orElseThrow().status();
    }

    private static void await(BooleanSupplier condition, Duration timeout) throws Exception {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for the DEMO order transition");
    }
}
