package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.*;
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
class EarningsServiceTest {

    private static final List<OrderStatus> CHAIN = List.of(
            OrderStatus.SEARCHING, OrderStatus.OFFERED, OrderStatus.DRIVER_EN_ROUTE,
            OrderStatus.IN_PROGRESS, OrderStatus.COMPLETED);

    @Autowired EarningsService earningsService;
    @Autowired UserService userService;
    @Autowired OrderService orderService;
    @Autowired JdbcTemplate jdbc;

    // --- помощники ---

    private long newClient() {
        return userService.register("c" + System.nanoTime(), "pass1234", Role.CLIENT, "Клиент");
    }

    private long newDriver(String style) {
        long id = userService.register("d" + System.nanoTime(), "pass1234", Role.DRIVER, "Водитель");
        jdbc.update("update drivers set style = ? where user_id = ?", style, id);
        return id;
    }

    // Создаёт заказ и доводит до нужного статуса. ПОДПРАВЬ строку createOrder под свою сигнатуру.
    private long order(long clientId, Long driverId, BigDecimal price, OrderStatus target) {
        long id = orderService.createOrder(clientId, OrderType.values()[0] ,
                new Point(42.8745, 74.6125), new Point(42.8770, 74.6125), null);

        if (driverId != null) {
            orderService.setDriver(id, driverId);
        }
        if (price != null) {
            orderService.setPrice(id, price);
        }
        int start = CHAIN.indexOf(orderService.getOrder(id).get().status());
        int end = CHAIN.indexOf(target);
        for (int i = start + 1; i <= end; i++) {
            orderService.changeStatus(id, CHAIN.get(i));
        }
        return id;
    }

    private long completed(long clientId, long driverId, String price) {
        return order(clientId, driverId, new BigDecimal(price), OrderStatus.COMPLETED);
    }

    private int count(long driverId, String kind) {
        return jdbc.queryForObject(
                "select count(*) from earnings where driver_id = ? and kind = ?",
                Integer.class, driverId, kind);
    }

    private void insertRow(long driverId, String kind, String amount) {
        jdbc.update("insert into earnings(driver_id, kind, amount, note) values (?, ?, ?, 'тест')",
                driverId, kind, new BigDecimal(amount));
    }

    // --- тесты ---

    @Test
    void freeDriverGetsRideAndCommission() {
        long c = newClient();
        long d = newDriver("FREE");
        long o = completed(c, d, "200");

        earningsService.registerEarning(o);

        DriverEarnings e = earningsService.getDriverEarnings(d);
        assertEquals(new BigDecimal("200.00"), e.rides());
        assertEquals(new BigDecimal("-30.00"), e.commission());
        assertEquals(new BigDecimal("170.00"), e.net());
        assertEquals(1, e.ridesCount());
    }

    @Test
    void repeatCallDoesNotDuplicate() {
        long c = newClient();
        long d = newDriver("FREE");
        long o = completed(c, d, "200");

        earningsService.registerEarning(o);
        earningsService.registerEarning(o);

        assertEquals(1, count(d, "RIDE"));
        assertEquals(1, count(d, "COMMISSION"));
        assertEquals(new BigDecimal("170.00"), earningsService.getDriverEarnings(d).net());
    }

    @Test
    void fixDriverGetsNothing() {
        long c = newClient();
        long d = newDriver("FIX");
        long o = completed(c, d, "200");

        earningsService.registerEarning(o);

        Integer rows = jdbc.queryForObject(
                "select count(*) from earnings where driver_id = ?", Integer.class, d);
        assertEquals(0, rows);
    }
    @Test
    void bonusEveryTenthOrder() {
        long c = newClient();
        long d = newDriver("FREE");
        for (int i = 1; i <= 20; i++) {
            earningsService.registerEarning(completed(c, d, "100"));
            // бонус только на 10-м и 20-м, на 9-м и 11-м нет
            assertEquals(i / 10, count(d, "BONUS"), "после заказа №" + i);
        }
        assertEquals(new BigDecimal("1000.00"), earningsService.getDriverEarnings(d).bonus());
    }

    @Test
    void notCompletedOrderThrows() {
        long c = newClient();
        long d = newDriver("FREE");
        long o = order(c, d, new BigDecimal("200"), OrderStatus.IN_PROGRESS);

        assertThrows(IllegalStateException.class, () -> earningsService.registerEarning(o));
    }

    @Test
    void noDriverThrows() {
        long c = newClient();
        long d = newDriver("FREE");
        long o = completed(c, d, "200");
        jdbc.update("update orders set driver_id = null where id = ?", o);

        assertThrows(IllegalStateException.class, () -> earningsService.registerEarning(o));
    }

    @Test
    void noPriceThrows() {
        long c = newClient();
        long d = newDriver("FREE");
        long o = completed(c, d, "200");
        jdbc.update("update orders set price = null where id = ?", o);

        assertThrows(IllegalStateException.class, () -> earningsService.registerEarning(o));
    }

    @Test
    void missingOrderThrows() {
        assertThrows(IllegalArgumentException.class, () -> earningsService.registerEarning(999_999_999L));
    }

    @Test
    void summaryByKinds() {
        long c = newClient();
        long d = newDriver("FREE");
        earningsService.registerEarning(completed(c, d, "200"));
        insertRow(d, "SALARY", "1000.00");
        insertRow(d, "PENALTY", "-50.00");

        DriverEarnings e = earningsService.getDriverEarnings(d);

        assertEquals(new BigDecimal("200.00"), e.rides());
        assertEquals(new BigDecimal("-30.00"), e.commission());
        assertEquals(new BigDecimal("1000.00"), e.salary());
        assertEquals(new BigDecimal("0.00"), e.bonus());
        assertEquals(new BigDecimal("-50.00"), e.penalty());
        assertEquals(new BigDecimal("1120.00"), e.net());
        assertEquals(1, e.ridesCount());
    }

    @Test
    void latestIsLimitedTo20AndNewestFirst() {
        long d = newDriver("FREE");
        for (int i = 0; i < 25; i++) {
            insertRow(d, "BONUS", "1.00");
        }

        DriverEarnings e = earningsService.getDriverEarnings(d);

        assertEquals(20, e.latest().size());
        assertTrue(e.latest().get(0).id() > e.latest().get(19).id());
        assertEquals(new BigDecimal("25.00"), e.net());
    }

    @Test
    void missingDriverThrows() {
        assertThrows(IllegalArgumentException.class, () -> earningsService.getDriverEarnings(999_999_999L));
    }

    @Test
    void ridesCountCountsOnlyRide() {
        long c = newClient();
        long d = newDriver("FREE");
        assertEquals(0, earningsService.ridesCount(d));

        earningsService.registerEarning(completed(c, d, "100"));
        earningsService.registerEarning(completed(c, d, "100"));
        insertRow(d, "BONUS", "500.00");

        assertEquals(2, earningsService.ridesCount(d));
    }
}