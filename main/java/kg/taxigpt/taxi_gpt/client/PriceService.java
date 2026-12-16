package kg.taxigpt.taxi_gpt.client;

import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class PriceService {

    private static final String NO_PATH_MESSAGE =
            "Нет пути между точками заказа";

    // Разбивка стоимости заказа.
    public record PriceBreakdown(
            double distanceKm,
            int paidWaitMinutes,
            BigDecimal distancePart,
            BigDecimal waitPart,
            BigDecimal total
    ) {
    }

    private final OrderService orderService;
    private final RoadRouteService roadRouteService;
    private final SettingsService settingsService;
    private final JdbcTemplate jdbcTemplate;

    public PriceService(
            OrderService orderService,
            RoadRouteService roadRouteService,
            SettingsService settingsService,
            JdbcTemplate jdbcTemplate
    ) {
        this.orderService = orderService;
        this.roadRouteService = roadRouteService;
        this.settingsService = settingsService;
        this.jdbcTemplate = jdbcTemplate;
    }

    // Расчёт с текущим временем.
    public BigDecimal calculatePrice(long orderId) {
        return calculatePrice(orderId, LocalDateTime.now());
    }

    public BigDecimal calculatePrice(
            long orderId,
            LocalDateTime now
    ) {
        return breakdown(orderId, now).total();
    }

    // Полная разбивка стоимости.
    public PriceBreakdown breakdown(
            long orderId,
            LocalDateTime now
    ) {
        Order order = orderService.getOrder(orderId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Нет заказа: " + orderId
                        )
                );

        List<Point> routePoints = new ArrayList<>();
        routePoints.add(order.from());

        // Загружаем остановки в порядке следования.
        List<Point> stops = jdbcTemplate.query(
                "SELECT lat, lon FROM order_stops " +
                        "WHERE order_id = ? ORDER BY seq",
                (rs, rowNum) -> new Point(
                        rs.getDouble("lat"),
                        rs.getDouble("lon")
                ),
                orderId
        );

        routePoints.addAll(stops);
        routePoints.add(order.to());

        // Складываем дорожные расстояния всех звеньев.
        double totalMeters = 0.0;

        for (int i = 0; i < routePoints.size() - 1; i++) {

            double segmentMeters =
                    roadRouteService.roadDistanceMeters(
                            routePoints.get(i),
                            routePoints.get(i + 1)
                    );

            if (Double.isNaN(segmentMeters)) {
                throw new IllegalStateException(NO_PATH_MESSAGE);
            }

            totalMeters += segmentMeters;
        }

        double distanceKm = totalMeters / 1000.0;

        // Тарифы читаем только через SettingsService.
        BigDecimal pricePerKm = BigDecimal.valueOf(
                settingsService.getNumber("price_per_km")
        );

        BigDecimal waitPricePerMinute = BigDecimal.valueOf(
                settingsService.getNumber("wait_price_per_minute")
        );

        int freeWaitSeconds = (int)
                settingsService.getNumber("wait_free_seconds");

        // Стоимость расстояния.
        BigDecimal distancePart =
                BigDecimal.valueOf(distanceKm)
                        .multiply(pricePerKm)
                        .setScale(2, RoundingMode.HALF_UP);
        // Стоимость ожидания.
        int paidWaitMinutes = calculatePaidWaitMinutes(
                orderId,
                now,
                freeWaitSeconds
        );

        BigDecimal waitPart =
                BigDecimal.valueOf(paidWaitMinutes)
                        .multiply(waitPricePerMinute)
                        .setScale(2, RoundingMode.HALF_UP);

        // Итог округляется до целого сома.
        BigDecimal total = distancePart
                .add(waitPart)
                .setScale(0, RoundingMode.HALF_UP)
                .setScale(2, RoundingMode.UNNECESSARY);

        return new PriceBreakdown(
                distanceKm,
                paidWaitMinutes,
                distancePart,
                waitPart,
                total
        );
    }

    // Рассчитать цену и сохранить её в заказе.
    public BigDecimal calculateAndSavePrice(long orderId) {

        BigDecimal price = calculatePrice(
                orderId,
                LocalDateTime.now()
        );

        orderService.setPrice(orderId, price);

        return price;
    }

    // Суммируем все отдельные периоды ожидания.
    private int calculatePaidWaitMinutes(
            long orderId,
            LocalDateTime now,
            int freeWaitSeconds
    ) {

        List<Order.StatusEntry> history =
                orderService.getStatusHistory(orderId);

        int totalPaidMinutes = 0;

        for (int i = 0; i < history.size(); i++) {

            Order.StatusEntry entry = history.get(i);

            if (entry.status() !=
                    kg.taxigpt.taxi_gpt.core.OrderStatus.WAITING_AT_STOP) {
                continue;
            }

            LocalDateTime waitEnd;

            if (i + 1 < history.size()) {
                // Ожидание закончилось при следующем статусе.
                waitEnd = history.get(i + 1).changedAt();
            } else {
                // Водитель ещё ждёт.
                waitEnd = now;
            }

            long durationSeconds = Math.max(
                    0L,
                    Duration.between(
                            entry.changedAt(),
                            waitEnd
                    ).getSeconds()
            );

            long paidSeconds = Math.max(
                    0L,
                    durationSeconds - freeWaitSeconds
            );

            // Каждая начатая минута считается полной.
            int paidMinutes = (int)
                    ((paidSeconds + 59L) / 60L);

            totalPaidMinutes += paidMinutes;
        }

        return totalPaidMinutes;
    }
}