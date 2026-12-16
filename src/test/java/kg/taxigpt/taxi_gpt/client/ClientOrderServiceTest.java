package kg.taxigpt.taxi_gpt.client;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.UserService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import kg.taxigpt.taxi_gpt.rating.DriverRatingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ClientOrderServiceTest {

    private static final Point A = new Point(42.8745, 74.6125);
    private static final Point B = new Point(42.8770, 74.6125);

    @Autowired ClientOrderService service;
    @Autowired OrderService orderService;
    @Autowired UserService userService;
    @Autowired RoadRouteService roadRouteService;
    @Autowired PriceService priceService;
    @Autowired DriverRatingService driverRatingService;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        // Чужие водители не должны мешать тестам (откат транзакции вернёт всё назад)
        jdbc.update("UPDATE drivers SET is_online = false");
    }

    // ---------- помощники ----------

    // ВНИМАНИЕ: если сигнатура userService.register другая, поправь ТОЛЬКО эту строку
    private long newUser(String role) {
        String unique = role.toLowerCase() + System.nanoTime();
        return userService.register(unique, "pass1234", Role.valueOf(role), "Тест" + unique);
    }

    private long newClient() {
        return newUser("CLIENT");
    }

    private long newDriver() {
        long id = newUser("DRIVER");
        int updated = jdbc.update("UPDATE drivers SET is_online = true, is_busy = false, rating = 50, "
                + "lat = 42.8745, lon = 74.6125 WHERE user_id = ?", id);
        if (updated == 0) {
            jdbc.update("INSERT INTO drivers(user_id, rating, is_busy, is_online, lat, lon) "
                    + "VALUES (?, 50, false, true, 42.8745, 74.6125)", id);
        }
        return id;
    }

    private OrderStatus statusOf(long orderId) {
        return orderService.getOrder(orderId).orElseThrow().status();
    }

    /** Заказ без запуска подбора (статус SEARCHING). */
    private long rawOrder(long clientId) {
        return orderService.createOrder(clientId, OrderType.valueOf(OrderType.values()[0].name()), A, B, List.of());
    }

    private void forceStatus(long orderId, OrderStatus status, Long driverId) {
        jdbc.update("UPDATE orders SET status = ?, driver_id = ? WHERE id = ?", status.name(), driverId, orderId);
    }

    private boolean isBusy(long driverId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT is_busy FROM drivers WHERE user_id = ?", Boolean.class, driverId));
    }

    private int ratingOf(long driverId) {
        return jdbc.queryForObject("SELECT rating FROM drivers WHERE user_id = ?", Integer.class, driverId);
    }

    private OrderType type() {
        return OrderType.values()[0];
    }

    // ---------- createClientOrder ----------

    @Test
    void createWithDriverOffersOrder() {
        long client = newClient();
        newDriver();
        long id = service.createClientOrder(client, type(), A, B, List.of());
        Order order = orderService.getOrder(id).orElseThrow();
        assertEquals(OrderStatus.OFFERED, order.status());
        // Точки на дорогах: повторная привязка не двигает их
        Point snappedA = roadRouteService.snapToRoad(A.lat(), A.lon()).point();
        assertEquals(snappedA, order.from());
        Point again = roadRouteService.snapToRoad(order.from().lat(), order.from().lon()).point();
        assertEquals(order.from(), again);
    }

    @Test
    void createWithoutDriversNoDriverFound() {
        long client = newClient();
        long id = service.createClientOrder(client, type(), A, B, List.of());
        assertEquals(OrderStatus.NO_DRIVER_FOUND, statusOf(id));
    }

    @Test
    void secondActiveOrderForbidden() {
        long client = newClient();
        newDriver();
        service.createClientOrder(client, type(), A, B, List.of());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.createClientOrder(client, type(), A, B, List.of()));
        assertEquals("У вас уже есть активный заказ", ex.getMessage());
    }

    @Test
    void moreThanThreeStopsForbidden() {
        long client = newClient();
        List<Point> stops = List.of(A, B, A, B);
        assertThrows(IllegalArgumentException.class,
                () -> service.createClientOrder(client, type(), A, B, stops));
    }

    @Test
    void nonClientForbidden() {
        long driver = newDriver();
        assertThrows(IllegalArgumentException.class,
                () -> service.createClientOrder(driver, type(), A, B, List.of()));
    }

    // ---------- estimate ----------

    @Test
    void estimateMatchesPriceService() {
        long client = newClient();
        ClientOrderService.PriceEstimate est = service.estimate(A, B, List.of());
        long id = rawOrder(client);
        BigDecimal expected = priceService.calculatePrice(id);
        assertEquals(0, expected.compareTo(est.price()));
        assertTrue(est.distanceKm() > 0);
        assertEquals(2, est.price().scale());
    }

    // ---------- cancelByClient ----------

    @Test
    void cancelFromSearching() {
        long client = newClient();
        long id = rawOrder(client);
        service.cancelByClient(id);
        assertEquals(OrderStatus.CANCELLED_BY_CLIENT, statusOf(id));
    }

    @Test
    void cancelFromOfferedNoPenalty() {
        long client = newClient();
        long driver = newDriver();
        long id = service.createClientOrder(client, type(), A, B, List.of());
        assertEquals(OrderStatus.OFFERED, statusOf(id));
        service.cancelByClient(id);
        assertEquals(OrderStatus.CANCELLED_BY_CLIENT, statusOf(id));
        assertEquals(50, ratingOf(driver)); // штрафа нет
        assertFalse(isBusy(driver));
    }

    @Test
    void cancelAfterAcceptFreesDriver() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.DRIVER_EN_ROUTE, driver);
        jdbc.update("UPDATE drivers SET is_busy = true WHERE user_id = ?", driver);
        service.cancelByClient(id);
        assertEquals(OrderStatus.CANCELLED_BY_CLIENT, statusOf(id));
        assertFalse(isBusy(driver));
    }

    @Test
    void cancelCompletedForbidden() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.COMPLETED, driver);
        assertThrows(IllegalStateException.class, () -> service.cancelByClient(id));
    }

    // ---------- submitReview ----------

    @Test
    void reviewChangesRating() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.COMPLETED, driver);
        service.submitReview(id, 5);
        assertEquals(52, ratingOf(driver)); // 5 звёзд: 50 -> 52
    }

    @Test
    void reviewTwiceForbidden() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.COMPLETED, driver);
        service.submitReview(id, 4);
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.submitReview(id, 5));
        assertEquals("Отзыв уже оставлен", ex.getMessage());
    }

    @Test
    void reviewBadStarsForbidden() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.COMPLETED, driver);
        assertThrows(IllegalArgumentException.class, () -> service.submitReview(id, 0));
        assertThrows(IllegalArgumentException.class, () -> service.submitReview(id, 6));
    }

    @Test
    void reviewNotCompletedForbidden() {
        long client = newClient();
        long driver = newDriver();
        long id = rawOrder(client);
        forceStatus(id, OrderStatus.IN_PROGRESS, driver);
        assertThrows(IllegalStateException.class, () -> service.submitReview(id, 5));
    }

    // ---------- история, активный заказ ----------

    @Test
    void clientOrdersNewestFirstWithStars() {
        long client = newClient();
        long driver = newDriver();
        long first = rawOrder(client);
        forceStatus(first, OrderStatus.COMPLETED, driver);
        service.submitReview(first, 4);
        long second = rawOrder(client);

        List<ClientOrderService.ClientOrderRow> rows = service.getClientOrders(client);
        assertEquals(2, rows.size());
        assertEquals(second, rows.get(0).orderId());
        assertNull(rows.get(0).stars());
        assertEquals(first, rows.get(1).orderId());
        assertEquals(4, rows.get(1).stars());
        assertEquals("Поездка завершена", rows.get(1).statusText());
    }

    @Test
    void activeOrderIdWorks() {
        long client = newClient();
        assertTrue(service.activeOrderId(client).isEmpty());
        long id = rawOrder(client);
        assertEquals(id, service.activeOrderId(client).orElseThrow());
        service.cancelByClient(id);
        assertTrue(service.activeOrderId(client).isEmpty());
    }

    // ---------- liveView ----------

    @Test
    void liveViewWithoutDriver() {
        long client = newClient();
        long id = rawOrder(client);
        ClientOrderService.OrderLiveView v = service.liveView(id);
        assertEquals(OrderStatus.SEARCHING, v.status());
        assertEquals("Ищем водителя", v.statusText());
        assertNull(v.driverId());
        assertNull(v.driverName());
        assertNull(v.driverRating());
        assertNotNull(v.price());
    }

    @Test
    void liveViewWithDriverAndStopsInOrder() {
        long client = newClient();
        long driver = newDriver();
        Point s1 = new Point(42.8750, 74.6125);
        Point s2 = new Point(42.8760, 74.6125);
        long id = orderService.createOrder(client, type(), A, B, List.of(s1, s2));
        forceStatus(id, OrderStatus.DRIVER_EN_ROUTE, driver);

        ClientOrderService.OrderLiveView v = service.liveView(id);
        assertEquals(driver, v.driverId());
        assertNotNull(v.driverName());
        assertEquals(50, v.driverRating());
        assertEquals(42.8745, v.driverLat(), 1e-9);
        assertEquals(74.6125, v.driverLon(), 1e-9);
        assertEquals(2, v.stops().size());
        assertEquals(s1, v.stops().get(0));
        assertEquals(s2, v.stops().get(1));
    }
}
