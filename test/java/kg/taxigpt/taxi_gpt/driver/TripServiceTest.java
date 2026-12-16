package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.client.PriceService;
import kg.taxigpt.taxi_gpt.core.*;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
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
class TripServiceTest {

    @Autowired TripService tripService;
    @Autowired UserService userService;
    @Autowired OrderService orderService;
    @Autowired RoadRouteService roadRouteService;
    @Autowired JdbcTemplate jdbc;
    @Autowired DemoRuntimeGate demoRuntimeGate;

    private static final Point FROM = new Point(42.8745, 74.6125);
    private static final Point TO = new Point(42.8770, 74.6125);

    // ---- помощники (если register/createOrder у вас с другими параметрами, правьте ТОЛЬКО здесь) ----

    private static long counter = System.nanoTime() % 1_000_000;

    private long newClient() {
        return userService.register("+99670" + (counter++), "pass1234", Role.CLIENT, "Клиент E5");
    }

    private long newDriver() {
        return userService.register("+99671" + (counter++), "pass1234", Role.DRIVER, "Водитель E5");
    }

    private long newOrder(long clientId, List<Point> stops) {
        return orderService.createOrder(clientId, OrderType.PASSENGER, FROM, TO, stops);
    }

    /** Заказ с водителем в статусе DRIVER_EN_ROUTE, водитель занят. */
    private long[] orderEnRoute(List<Point> stops) {
        long client = newClient();
        long driver = newDriver();
        long order = newOrder(client, stops);
        orderService.setDriver(order, driver);
        orderService.changeStatus(order, OrderStatus.OFFERED);
        orderService.changeStatus(order, OrderStatus.DRIVER_EN_ROUTE);
        jdbc.update("UPDATE drivers SET is_busy = true WHERE user_id = ?", driver);
        return new long[]{order, driver};
    }

    private long orderInProgress(List<Point> stops) {
        long[] od = orderEnRoute(stops);
        tripService.pickUpClient(od[0]);
        return od[0];
    }

    private OrderStatus status(long orderId) {
        return orderService.getOrder(orderId).orElseThrow().status();
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    // ---- goOnline / goOffline ----

    @Test
    void goOnlineWithoutPositionForbidden() {
        long driver = newDriver();
        jdbc.update("UPDATE drivers SET lat = NULL, lon = NULL WHERE user_id = ?", driver);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> tripService.goOnline(driver));
        assertEquals("Сначала укажите положение", e.getMessage());
    }

    @Test
    void goOnlineWithPositionWorksAndLogsEvent() {
        long driver = newDriver();
        tripService.setPosition(driver, 42.8745, 74.6125);
        int before = count("SELECT COUNT(*) FROM events WHERE type = 'DRIVER_ONLINE' AND driver_id = ?", driver);
        tripService.goOnline(driver);
        Boolean online = jdbc.queryForObject("SELECT is_online FROM drivers WHERE user_id = ?", Boolean.class, driver);
        assertTrue(online);
        int after = count("SELECT COUNT(*) FROM events WHERE type = 'DRIVER_ONLINE' AND driver_id = ?", driver);
        assertEquals(before + 1, after);
    }

    @Test
    void goOfflineBusyDriverForbidden() {
        long[] od = orderEnRoute(List.of());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> tripService.goOffline(od[1]));
        assertEquals("Нельзя уйти с линии во время заказа", e.getMessage());
    }

    @Test
    void goOfflineFreeDriverWorks() {
        long driver = newDriver();
        tripService.setPosition(driver, 42.8745, 74.6125);
        tripService.goOnline(driver);
        tripService.goOffline(driver);
        Boolean online = jdbc.queryForObject("SELECT is_online FROM drivers WHERE user_id = ?", Boolean.class, driver);
        assertFalse(online);
    }

    @Test
    void demoDriverControlsAreBlockedWhenModeIsOff() {
        demoRuntimeGate.disable();
        long demoDriver = newDriver();
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoDriver);

        assertThrows(IllegalStateException.class, () -> tripService.setPosition(demoDriver, 42.8745, 74.6125));
        assertThrows(IllegalStateException.class, () -> tripService.goOnline(demoDriver));
        assertFalse(jdbc.queryForObject("SELECT is_online FROM drivers WHERE user_id=?", Boolean.class, demoDriver));
    }

    // ---- setPosition ----

    @Test
    void setPositionSnapsToRoad() {
        long driver = newDriver();
        Point p = tripService.setPosition(driver, 42.87452, 74.61253);
        // повторная привязка не должна сдвигать точку больше чем на 1 м
        Point again = roadRouteService.snapToRoad(p.lat(), p.lon()).point();
        assertTrue(meters(p, again) < 1.0, "точка должна лежать на дороге");
        Double lat = jdbc.queryForObject("SELECT lat FROM drivers WHERE user_id = ?", Double.class, driver);
        Double lon = jdbc.queryForObject("SELECT lon FROM drivers WHERE user_id = ?", Double.class, driver);
        assertEquals(p.lat(), lat, 1e-9);
        assertEquals(p.lon(), lon, 1e-9);
    }

    @Test
    void setPositionBusyDriverForbidden() {
        long[] od = orderEnRoute(List.of());
        assertThrows(IllegalStateException.class, () -> tripService.setPosition(od[1], 42.8745, 74.6125));
    }

    // ---- activeOrderId ----

    @Test
    void activeOrderIdWorks() {
        long driver = newDriver();
        assertTrue(tripService.activeOrderId(driver).isEmpty());
        long[] od = orderEnRoute(List.of());
        assertEquals(od[0], tripService.activeOrderId(od[1]).orElseThrow());
    }

    // ---- pickUpClient ----

    @Test
    void pickUpClientFromRightStatus() {
        long[] od = orderEnRoute(List.of());
        tripService.pickUpClient(od[0]);
        assertEquals(OrderStatus.IN_PROGRESS, status(od[0]));
    }

    @Test
    void pickUpClientFromWrongStatusForbidden() {
        long order = orderInProgress(List.of());
        assertThrows(IllegalStateException.class, () -> tripService.pickUpClient(order));
    }

    @Test
    void unknownOrderGivesIllegalArgument() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tripService.pickUpClient(999_999_999L));
        assertEquals("Нет заказа: 999999999", e.getMessage());
    }

    // ---- startWaiting / resumeTrip ----

    @Test
    void startWaitingWithOneStopWorksSecondTimeForbidden() {
        long order = orderInProgress(List.of(new Point(42.8758, 74.6125)));
        tripService.startWaiting(order);
        assertEquals(OrderStatus.WAITING_AT_STOP, status(order));
        tripService.resumeTrip(order);
        assertEquals(OrderStatus.IN_PROGRESS, status(order));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> tripService.startWaiting(order));
        assertEquals("Нет остановок для ожидания", e.getMessage());
    }

    @Test
    void startWaitingWithoutStopsForbidden() {
        long order = orderInProgress(List.of());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> tripService.startWaiting(order));
        assertEquals("Нет остановок для ожидания", e.getMessage());
    }

    @Test
    void resumeTripFromWrongStatusForbidden() {
        long order = orderInProgress(List.of());
        assertThrows(IllegalStateException.class, () -> tripService.resumeTrip(order));
    }

    // ---- finishTrip ----

    @Test
    void finishTripCompletesAndFreesDriverAndPaysFreeDriver() {
        long[] od = orderEnRoute(List.of());
        jdbc.update("UPDATE drivers SET style = 'FREE' WHERE user_id = ?", od[1]);
        tripService.pickUpClient(od[0]);
        BigDecimal price = tripService.finishTrip(od[0]);
        assertNotNull(price);
        assertEquals(OrderStatus.COMPLETED, status(od[0]));
        BigDecimal saved = jdbc.queryForObject("SELECT price FROM orders WHERE id = ?", BigDecimal.class, od[0]);
        assertNotNull(saved);
        Boolean busy = jdbc.queryForObject("SELECT is_busy FROM drivers WHERE user_id = ?", Boolean.class, od[1]);
        assertFalse(busy);
        assertEquals(1, count("SELECT COUNT(*) FROM earnings WHERE order_id = ? AND kind = 'RIDE'", od[0]));
        assertEquals(1, count("SELECT COUNT(*) FROM earnings WHERE order_id = ? AND kind = 'COMMISSION'", od[0]));
    }

    @Test
    void finishTripFixDriverHasNoEarnings() {
        long[] od = orderEnRoute(List.of());
        jdbc.update("UPDATE drivers SET style = 'FIX' WHERE user_id = ?", od[1]);
        tripService.pickUpClient(od[0]);
        tripService.finishTrip(od[0]);
        assertEquals(0, count("SELECT COUNT(*) FROM earnings WHERE order_id = ?", od[0]));
    }

    @Test
    void finishTripFromWaitingForbidden() {
        long order = orderInProgress(List.of(new Point(42.8758, 74.6125)));
        tripService.startWaiting(order);
        assertThrows(IllegalStateException.class, () -> tripService.finishTrip(order));
    }

    @Test
    void finishTripFromEnRouteForbidden() {
        long[] od = orderEnRoute(List.of());
        assertThrows(IllegalStateException.class, () -> tripService.finishTrip(od[0]));
    }

    // расстояние между точками в метрах (простая формула)
    private static double meters(Point a, Point b) {
        double dLat = (a.lat() - b.lat()) * 111_320.0;
        double dLon = (a.lon() - b.lon()) * 111_320.0 * Math.cos(Math.toRadians(a.lat()));
        return Math.sqrt(dLat * dLat + dLon * dLon);
    }
}
