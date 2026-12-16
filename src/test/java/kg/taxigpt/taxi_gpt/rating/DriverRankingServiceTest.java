package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import kg.taxigpt.taxi_gpt.core.UserService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Transactional
class DriverRankingServiceTest {

    @Autowired
    UserService userService;
    @Autowired
    OrderService orderService;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RoadRouteService roads;
    @Autowired
    DriverRankingService ranking;
    @Autowired
    DemoRuntimeGate demoRuntimeGate;
    @Autowired
    RatingLevelService levels;
    private static int counter = 0;

    // ---------- Вспомогательные методы ----------

    // Точка, прижатая к дороге
    private Point snap(double lat, double lon) {
        return roads.snapToRoad(lat, lon).point();
    }

    private Point center() {
        return snap(42.8745, 74.6125);
    }

    private Point near1() {
        return snap(42.8755, 74.6125); // ~110 м от центра
    }

    private Point near2() {
        return snap(42.8770, 74.6125); // ~280 м от центра
    }

    private Point far() {
        return snap(42.862, 74.595); // дальний угол
    }
    // Ищем точку на дороге: дальше minKm, но не дальше maxKm от точки from
    private Point pointBetween(double minKm, double maxKm, Point from) {
        for (int i = 5; i <= 60; i++) {
            Point north = snap(42.8745 + i * 0.002, 74.6125);
            double dn = km(north, from);
            if (dn > minKm && dn <= maxKm) {
                return north;
            }
            Point west = snap(42.8745, 74.6125 - i * 0.003);
            double dw = km(west, from);
            if (dw > minKm && dw <= maxKm) {
                return west;
            }
        }
        return null;
    }
    private String uniqueLogin(String prefix) {
        counter++;
        return prefix + "_" + System.nanoTime() + "_" + counter;
    }

    private long newClient() {
        return userService.register(uniqueLogin("c2client"), "pass123", Role.CLIENT, "Клиент C2");
    }

    // Создаём водителя; p == null значит «позиция неизвестна»
    private long newDriver(int rating, Point p, boolean busy, boolean online) {
        long id = userService.register(uniqueLogin("c2driver"), "pass123", Role.DRIVER, "Водитель C2");
        if (p == null) {
            jdbc.update("UPDATE drivers SET rating = ?, is_busy = ?, is_online = ?, lat = NULL, lon = NULL "
                    + "WHERE user_id = ?", rating, busy, online, id);
        } else {
            jdbc.update("UPDATE drivers SET rating = ?, is_busy = ?, is_online = ?, lat = ?, lon = ? "
                    + "WHERE user_id = ?", rating, busy, online, p.lat(), p.lon(), id);
        }
        return id;
    }

    private long newDriver(int rating, Point p) {
        return newDriver(rating, p, false, true);
    }

    private long newOrder(OrderType type, Point from) {
        long clientId = newClient();
        return orderService.createOrder(clientId, type, from, near2(), List.of());
    }

    // Расстояние по дорогам в км
    private double km(Point a, Point b) {
        return roads.roadDistanceMeters(a, b) / 1000.0;
    }

    private RankedDriver find(List<RankedDriver> list, long driverId) {
        return list.stream().filter(r -> r.driverId() == driverId).findFirst().orElse(null);
    }

    private int indexOf(List<RankedDriver> list, long driverId) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).driverId() == driverId) {
                return i;
            }
        }
        return -1;
    }

    // ---------- Тесты ----------

    @Test
    void scoreIsRatingMinusDistanceTimesTenAndListIsSorted() {
        Point from = center();
        long d1 = newDriver(50, near1());
        long d2 = newDriver(70, near2());
        long d3 = newDriver(30, from);
        long orderId = newOrder(OrderType.PASSENGER, from);

        List<RankedDriver> list = ranking.rankDrivers(orderId);
        long[] ids = {d1, d2, d3};
        int[] ratings = {50, 70, 30};
        Point[] points = {near1(), near2(), from};
        for (int i = 0; i < ids.length; i++) {
            RankedDriver r = find(list, ids[i]);
            assertNotNull(r, "Водитель должен быть в списке: " + ids[i]);
            double expected = ratings[i] - km(points[i], from) * 10;
            assertEquals(expected, r.score(), 1e-6);
            assertEquals(ratings[i], r.rating());
        }
        for (int i = 0; i + 1 < list.size(); i++) {
            assertTrue(list.get(i).score() >= list.get(i + 1).score(), "Список должен идти по убыванию баллов");
        }
    }

    @Test
    void sameLocationHigherRatingWins() {
        Point from = center();
        long low = newDriver(50, near1());
        long high = newDriver(60, near1());
        long orderId = newOrder(OrderType.PASSENGER, from);

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertTrue(indexOf(list, high) >= 0 && indexOf(list, low) >= 0);
        assertTrue(indexOf(list, high) < indexOf(list, low));
    }

    @Test
    void sameRatingCloserWins() {
        Point from = center();
        long closer = newDriver(50, near1());
        long farther = newDriver(50, near2());
        long orderId = newOrder(OrderType.PASSENGER, from);

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertTrue(km(near1(), from) < km(near2(), from), "Точки подобраны неверно");
        assertTrue(indexOf(list, closer) >= 0 && indexOf(list, farther) >= 0);
        assertTrue(indexOf(list, closer) < indexOf(list, farther));
    }

    @Test
    void closerLowerRatingBeatsFartherHigherRating() {
        Point from = center();
        double radius60 = levels.getRadiusKm(60);
        // Точка дальше 1 км, но внутри радиуса рейтинга 60
        Point mid = pointBetween(1.05, radius60 - 0.05, from);
        assertNotNull(mid, "Не нашлась точка между 1 км и радиусом рейтинга 60 = " + radius60 + " км");

        // A: рейтинг 50 прямо у заказа; B: рейтинг 60 дальше
        long a = newDriver(50, from);
        long b = newDriver(60, mid);
        long orderId = newOrder(OrderType.PASSENGER, from);

        double kmA = km(from, from);
        double kmB = km(mid, from);
        double scoreA = 50 - kmA * 10;
        double scoreB = 60 - kmB * 10;
        assertTrue(kmB > 1.0, "B должен быть дальше 1 км, а он: " + kmB);
        assertTrue(scoreB < scoreA, "Баллы B должны быть ниже: A=" + scoreA + ", B=" + scoreB);

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertTrue(indexOf(list, a) >= 0, "A должен быть в списке");
        assertTrue(indexOf(list, b) >= 0, "B должен быть в списке (радиус " + radius60 + " км)");
        assertTrue(indexOf(list, a) < indexOf(list, b));
    }

    @Test
    void busyOfflineAndNoPositionAreExcluded() {
        Point from = center();
        long ok = newDriver(50, near1());
        long busy = newDriver(50, near1(), true, true);
        long offline = newDriver(50, near1(), false, false);
        long noPos = newDriver(50, null, false, true);
        long orderId = newOrder(OrderType.PASSENGER, from);

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertTrue(indexOf(list, ok) >= 0);
        assertNull(find(list, busy));
        assertNull(find(list, offline));
        assertNull(find(list, noPos));
    }

    @Test
    void realAndDemoOrdersOnlyRankDriversFromTheSameOrigin() {
        Point from = center();
        long realDriver = newDriver(60, from);
        long demoDriver = newDriver(70, from);
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoDriver);
        long realOrder = newOrder(OrderType.PASSENGER, from);
        long demoClient = newClient();
        jdbc.update("UPDATE users SET is_demo=true WHERE id=?", demoClient);

        demoRuntimeGate.enable();
        try {
            long demoOrder = orderService.createOrder(demoClient, OrderType.PASSENGER, from, near2(), List.of());
            List<RankedDriver> realCandidates = ranking.rankDrivers(realOrder);
            List<RankedDriver> demoCandidates = ranking.rankDrivers(demoOrder);

            assertNotNull(find(realCandidates, realDriver));
            assertNull(find(realCandidates, demoDriver));
            assertNotNull(find(demoCandidates, demoDriver));
            assertNull(find(demoCandidates, realDriver));
        } finally {
            demoRuntimeGate.disable();
        }
    }

    @Test
    void driverOutsideOwnRadiusIsExcluded() {
        Point from = center();
        long tooFar = newDriver(10, far()); // рейтинг 10: радиус 1 км
        long orderId = newOrder(OrderType.PASSENGER, from);

        assertTrue(km(far(), from) > 1.0, "Дальний угол должен быть дальше 1 км");

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertNull(find(list, tooFar));
    }

    @Test
    void ratingFifteenCannotTakePassengerButCanTakeParcel() {
        Point from = center();
        long driver = newDriver(15, from);
        long passengerOrder = newOrder(OrderType.PASSENGER, from);
        long parcelOrder = newOrder(OrderType.PARCEL, from);

        assertNull(find(ranking.rankDrivers(passengerOrder), driver));
        assertNotNull(find(ranking.rankDrivers(parcelOrder), driver));
    }
    @Test
    void driverWithExistingOfferIsExcluded() {
        Point from = center();
        long rejected = newDriver(50, near1());
        long fresh = newDriver(50, near1());
        long orderId = newOrder(OrderType.PASSENGER, from);
        jdbc.update("INSERT INTO offers (order_id, driver_id, offered_at, result, answered_at) "
                + "VALUES (?, ?, now(), 'REJECTED', now())", orderId, rejected);

        List<RankedDriver> list = ranking.rankDrivers(orderId);

        assertNull(find(list, rejected));
        assertNotNull(find(list, fresh));
    }

    @Test
    void equalScoreAndDistanceOrderedByDriverIdAndStable() {
        Point from = center();
        long first = newDriver(50, near1());
        long second = newDriver(50, near1());
        long orderId = newOrder(OrderType.PASSENGER, from);

        List<RankedDriver> list1 = ranking.rankDrivers(orderId);
        List<RankedDriver> list2 = ranking.rankDrivers(orderId);

        long lowerId = Math.min(first, second);
        long higherId = Math.max(first, second);
        assertTrue(indexOf(list1, lowerId) >= 0 && indexOf(list1, higherId) >= 0);
        assertTrue(indexOf(list1, lowerId) < indexOf(list1, higherId));
        assertEquals(list1, list2, "Повторный вызов должен дать тот же порядок");
    }

    @Test
    void unknownOrderThrows() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ranking.rankDrivers(999_999_999L));
        assertEquals("Нет заказа: 999999999", ex.getMessage());
    }
}
