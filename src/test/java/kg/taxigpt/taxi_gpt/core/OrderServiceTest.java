package kg.taxigpt.taxi_gpt.core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class OrderServiceTest {

    @Autowired
    private OrderService orders;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DemoRuntimeGate demoRuntimeGate;

    private static final Point FROM = new Point(42.87, 74.59);
    private static final Point TO = new Point(42.90, 74.60);

    // Вставляем клиента напрямую в БД (откатится вместе с тестом)
    private long newClient() {
        return jdbc.queryForObject(
                "INSERT INTO users (login, password_hash, role, name, is_virtual) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, "client_" + UUID.randomUUID(), "x", "CLIENT", "Тест клиент", false);
    }

    // Вставляем водителя (сначала users, потом drivers)
    private long newDriver() {
        long id = jdbc.queryForObject(
                "INSERT INTO users (login, password_hash, role, name, is_virtual) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, "driver_" + UUID.randomUUID(), "x", "DRIVER", "Тест водитель", false);
        jdbc.update("INSERT INTO drivers (user_id, rating, style, is_busy, is_online, lat, lon) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", id, 100, "FREE", false, true, 42.87, 74.59);
        return id;
    }

    private long newOrder() {
        return orders.createOrder(newClient(), OrderType.PASSENGER, FROM, TO, List.of());
    }

    @Test
    void createOrderSavesEverything() {
        long clientId = newClient();
        List<Point> stops = List.of(new Point(42.88, 74.595), new Point(42.89, 74.598));
        long id = orders.createOrder(clientId, OrderType.PARCEL, FROM, TO, stops);

        Order o = orders.getOrder(id).orElseThrow();
        assertEquals(OrderStatus.SEARCHING, o.status());
        assertEquals(clientId, o.clientId());
        assertEquals(OrderType.PARCEL, o.type());
        assertEquals(FROM, o.from());
        assertEquals(TO, o.to());
        assertNull(o.driverId());
        assertNull(o.price());

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT seq, lat, lon FROM order_stops WHERE order_id = ? ORDER BY seq", id);
        assertEquals(2, rows.size());
        assertEquals(1, ((Number) rows.get(0).get("seq")).intValue());
        assertEquals(2, ((Number) rows.get(1).get("seq")).intValue());
        assertEquals(42.88, ((Number) rows.get(0).get("lat")).doubleValue(), 1e-9);
        assertEquals(74.598, ((Number) rows.get(1).get("lon")).doubleValue(), 1e-9);

        List<Order.StatusEntry> history = orders.getStatusHistory(id);
        assertEquals(1, history.size());
        assertEquals(OrderStatus.SEARCHING, history.get(0).status());
    }

    @Test
    void createOrderWithNullStops() {
        long id = orders.createOrder(newClient(), OrderType.PASSENGER, FROM, TO, null);
        Integer cnt = jdbc.queryForObject(
                "SELECT count(*) FROM order_stops WHERE order_id = ?", Integer.class, id);
        assertEquals(0, cnt);
    }

    @Test
    void orderOwnershipUsesExplicitDemoFlagAndDemoClientRequiresModeOn() {
        long virtualButRealClient = newClient();
        jdbc.update("UPDATE users SET is_virtual=true WHERE id=?", virtualButRealClient);
        long virtualOrder = orders.createOrder(virtualButRealClient, OrderType.PASSENGER, FROM, TO, List.of());
        assertEquals(false, jdbc.queryForObject("SELECT is_demo FROM orders WHERE id=?", Boolean.class, virtualOrder));

        long demoClient = newClient();
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoClient);
        assertThrows(IllegalStateException.class,
                () -> orders.createOrder(demoClient, OrderType.PASSENGER, FROM, TO, List.of()));

        demoRuntimeGate.enable();
        try {
            long demoOrder = orders.createOrder(demoClient, OrderType.PASSENGER, FROM, TO, List.of());
            assertEquals(true, jdbc.queryForObject("SELECT is_demo FROM orders WHERE id=?", Boolean.class, demoOrder));
            assertTrue(orders.isDemoOrder(demoOrder));
        } finally {
            demoRuntimeGate.disable();
        }
    }

    @Test
    void demoMutationsAreBlockedWhenOffWhileRealOrdersContinue() {
        long demoClient = newClient();
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoClient);
        long demoOrder;
        demoRuntimeGate.enable();
        try {
            demoOrder = orders.createOrder(demoClient, OrderType.PASSENGER, FROM, TO, List.of());
        } finally {
            demoRuntimeGate.disable();
        }

        long realOrder = newOrder();
        assertThrows(IllegalStateException.class,
                () -> orders.changeStatus(demoOrder, OrderStatus.OFFERED));
        orders.changeStatus(realOrder, OrderStatus.OFFERED);
        assertEquals(OrderStatus.SEARCHING, orders.getOrder(demoOrder).orElseThrow().status());
        assertEquals(OrderStatus.OFFERED, orders.getOrder(realOrder).orElseThrow().status());
    }

    @Test
    void demoDriverCannotBeAssignedToRealOrder() {
        long demoDriver = newDriver();
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoDriver);
        long realOrder = newOrder();

        assertThrows(IllegalStateException.class, () -> orders.setDriver(realOrder, demoDriver));
        assertNull(orders.getOrder(realOrder).orElseThrow().driverId());
    }

    @Test
    void fullChainWithExplicitTime() {
        long id = newOrder();
        // Время в будущем, чтобы запись SEARCHING (now) шла первой
        LocalDateTime base = LocalDateTime.now().plusHours(1).truncatedTo(ChronoUnit.SECONDS);

        OrderStatus[] chain = {
                OrderStatus.OFFERED, OrderStatus.DRIVER_EN_ROUTE, OrderStatus.IN_PROGRESS,
                OrderStatus.WAITING_AT_STOP, OrderStatus.IN_PROGRESS,
                OrderStatus.WAITING_AT_STOP, OrderStatus.IN_PROGRESS, OrderStatus.COMPLETED
        };
        for (int i = 0; i < chain.length; i++) {
            orders.changeStatus(id, chain[i], base.plusMinutes(i + 1));
        }

        List<Order.StatusEntry> history = orders.getStatusHistory(id);
        assertEquals(chain.length + 1, history.size());
        assertEquals(OrderStatus.SEARCHING, history.get(0).status());
        for (int i = 0; i < chain.length; i++) {
            assertEquals(chain[i], history.get(i + 1).status());
            assertEquals(base.plusMinutes(i + 1), history.get(i + 1).changedAt());
        }

        // Второй вход в WAITING_AT_STOP: 6-й шаг цепочки
        assertEquals(base.plusMinutes(6),
                orders.getStatusTime(id, OrderStatus.WAITING_AT_STOP).orElseThrow());
        assertEquals(OrderStatus.COMPLETED, orders.getOrder(id).orElseThrow().status());
    }

    @Test
    void getStatusTimeEmptyIfNeverEntered() {
        long id = newOrder();
        assertTrue(orders.getStatusTime(id, OrderStatus.COMPLETED).isEmpty());
    }

    @Test
    void forbiddenTransitionSearchingToCompleted() {
        long id = newOrder();
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> orders.changeStatus(id, OrderStatus.COMPLETED));
        assertTrue(ex.getMessage().contains("Нельзя перейти из"));
        assertEquals(OrderStatus.SEARCHING, orders.getOrder(id).orElseThrow().status());
        assertEquals(1, orders.getStatusHistory(id).size());
    }

    @Test
    void forbiddenTransitionFromCompleted() {
        long id = newOrder();
        orders.changeStatus(id, OrderStatus.OFFERED);
        orders.changeStatus(id, OrderStatus.DRIVER_EN_ROUTE);
        orders.changeStatus(id, OrderStatus.IN_PROGRESS);
        orders.changeStatus(id, OrderStatus.COMPLETED);
        int before = orders.getStatusHistory(id).size();

        assertThrows(IllegalStateException.class,
                () -> orders.changeStatus(id, OrderStatus.IN_PROGRESS));
        assertEquals(OrderStatus.COMPLETED, orders.getOrder(id).orElseThrow().status());
        assertEquals(before, orders.getStatusHistory(id).size());
    }

    @Test
    void changeStatusUnknownOrder() {
        assertThrows(IllegalArgumentException.class,
                () -> orders.changeStatus(999_999_999L, OrderStatus.OFFERED));
    }

    @Test
    void getOrderUnknownIsEmpty() {
        assertTrue(orders.getOrder(999_999_999L).isEmpty());
    }

    @Test
    void setDriverAndPrice() {
        long id = newOrder();
        long driverId = newDriver();

        orders.setDriver(id, driverId);
        orders.setPrice(id, new BigDecimal("123.50"));

        Order o = orders.getOrder(id).orElseThrow();
        assertEquals(driverId, o.driverId());
        assertEquals(0, new BigDecimal("123.50").compareTo(o.price()));
    }
}
