package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.driver.DriverEarnings.EarningRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Заработок водителя (R-13)
@Service
public class EarningsService {

    private final JdbcTemplate jdbc;
    private final OrderService orderService;
    private final SettingsService settings;

    public EarningsService(JdbcTemplate jdbc, OrderService orderService, SettingsService settings) {
        this.jdbc = jdbc;
        this.orderService = orderService;
        this.settings = settings;
    }

    // Вызывается после завершения поездки
    @Transactional
    public void registerEarning(long orderId) {
        Order order = orderService.getOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Нет заказа: " + orderId));
        if (order.status() != OrderStatus.COMPLETED) {
            throw new IllegalStateException("Заказ " + orderId + " ещё не завершён");
        }
        if (order.driverId() == null) {
            throw new IllegalStateException("У заказа " + orderId + " нет водителя");
        }
        if (order.price() == null) {
            throw new IllegalStateException("У заказа " + orderId + " нет цены");
        }
        long driverId = order.driverId();

        // Идемпотентность: по этому заказу уже есть RIDE
        Integer already = jdbc.queryForObject(
                "select count(*) from earnings where order_id = ? and kind = 'RIDE'",
                Integer.class, orderId);
        if (already != null && already > 0) {
            return;
        }

        List<String> styles = jdbc.query(
                "select style from drivers where user_id = ?",
                (rs, i) -> rs.getString(1), driverId);
        if (styles.isEmpty()) {
            throw new IllegalStateException("Водитель " + driverId + " заказа " + orderId + " не найден");
        }
        // FIX: у него оклад, поездка денег не даёт
        if (!"FREE".equals(styles.get(0))) {
            return;
        }

        BigDecimal price = order.price().setScale(2, RoundingMode.HALF_UP);
        BigDecimal percent = BigDecimal.valueOf(settings.getNumber("service_commission_percent"));
        BigDecimal commission = price.multiply(percent)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);

        insert(driverId, orderId, "RIDE", price, null);
        insert(driverId, orderId, "COMMISSION", commission.negate(), "Комиссия сервиса");

        // Бонус за каждые N заказов (считаем и текущий)
        int every = (int) Math.round(settings.getNumber("free_driver_bonus_orders"));
        if (every > 0 && ridesCount(driverId) % every == 0) {
            BigDecimal bonus = BigDecimal.valueOf(settings.getNumber("free_driver_bonus_amount"))
                    .setScale(2, RoundingMode.HALF_UP);
            insert(driverId, orderId, "BONUS", bonus, "Бонус за " + every + " заказов");
        }
    }

    // Итоги по водителю
    @Transactional(readOnly = true)
    public DriverEarnings getDriverEarnings(long driverId) {
        Integer exists = jdbc.queryForObject(
                "select count(*) from drivers where user_id = ?", Integer.class, driverId);
        if (exists == null || exists == 0) {
            throw new IllegalArgumentException("Нет водителя: " + driverId);
        }

        // Суммы по видам
        Map<String, BigDecimal> sums = new HashMap<>();
        jdbc.query("select kind, sum(amount) from earnings where driver_id = ? group by kind",
                rs -> {
                    sums.put(rs.getString(1), rs.getBigDecimal(2));
                }, driverId);
        BigDecimal rides = sum(sums, "RIDE");
        BigDecimal commission = sum(sums, "COMMISSION");
        BigDecimal salary = sum(sums, "SALARY");
        BigDecimal bonus = sum(sums, "BONUS");
        BigDecimal penalty = sum(sums, "PENALTY");
        BigDecimal net = rides.add(commission).add(salary).add(bonus).add(penalty)
                .setScale(2, RoundingMode.HALF_UP);

        // Последние 20 строк, от новых к старым
        List<EarningRow> latest = jdbc.query(
                "select id, kind, amount, order_id, note, created_at from earnings "
                        + "where driver_id = ? order by created_at desc, id desc limit 20",
                (rs, i) -> {
                    long oid = rs.getLong("order_id");
                    Long orderId = rs.wasNull() ? null : oid;
                    return new EarningRow(
                            rs.getLong("id"),
                            rs.getString("kind"),
                            rs.getBigDecimal("amount").setScale(2, RoundingMode.HALF_UP),
                            orderId,
                            rs.getString("note"),
                            rs.getTimestamp("created_at").toLocalDateTime());
                }, driverId);

        return new DriverEarnings(rides, commission, salary, bonus, penalty, net,
                ridesCount(driverId), latest);
    }

    // Число строк RIDE у водителя
    public int ridesCount(long driverId) {
        Integer n = jdbc.queryForObject(
                "select count(*) from earnings where driver_id = ? and kind = 'RIDE'",
                Integer.class, driverId);
        return n == null ? 0 : n;
    }

    // Вставка одной строки в earnings
    private void insert(long driverId, long orderId, String kind, BigDecimal amount, String note) {
        jdbc.update("insert into earnings(driver_id, order_id, kind, amount, note) values (?, ?, ?, ?, ?)",
                driverId, orderId, kind, amount, note);
    }

    // Сумма по виду или 0.00
    private BigDecimal sum(Map<String, BigDecimal> sums, String kind) {
        return sums.getOrDefault(kind, BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }
}