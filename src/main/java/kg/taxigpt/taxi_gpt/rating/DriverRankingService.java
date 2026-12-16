package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// Подбор водителей по баллам: score = rating - расстояние_км * штраф_за_км
@Service
public class DriverRankingService {

    private static final String PENALTY_KEY = "distance_penalty_per_km";

    // Свободные онлайн-водители с известной позицией, которым ещё не делали предложение по заказу
    private static final String CANDIDATES_SQL =
            "SELECT d.user_id, d.rating, d.lat, d.lon FROM drivers d "
                    + "JOIN users u ON u.id = d.user_id AND u.role = 'DRIVER' "
                    + "WHERE d.is_online = true AND d.is_busy = false "
                    + "AND u.is_demo = (SELECT is_demo FROM orders WHERE id = ?) "
                    + "AND d.lat IS NOT NULL AND d.lon IS NOT NULL "
                    + "AND NOT EXISTS (SELECT 1 FROM offers o "
                    + "WHERE o.order_id = ? AND o.driver_id = d.user_id)";

    private final JdbcTemplate jdbc;
    private final OrderService orderService;
    private final RoadRouteService roadRouteService;
    private final RatingLevelService ratingLevelService;
    private final SettingsService settingsService;
    private final DemoRuntimeGate demoRuntimeGate;

    public DriverRankingService(JdbcTemplate jdbc,
                                OrderService orderService,
                                RoadRouteService roadRouteService,
                                RatingLevelService ratingLevelService,
                                SettingsService settingsService,
                                DemoRuntimeGate demoRuntimeGate) {
        this.jdbc = jdbc;
        this.orderService = orderService;
        this.roadRouteService = roadRouteService;
        this.ratingLevelService = ratingLevelService;
        this.settingsService = settingsService;
        this.demoRuntimeGate = demoRuntimeGate;
    }

    // Кандидат из базы (внутренняя запись)
    private record Candidate(long driverId, int rating, double lat, double lon) {
    }

    public List<RankedDriver> rankDrivers(long orderId) {
        // 1. Берём заказ
        Order order = orderService.getOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Нет заказа: " + orderId));

        boolean isDemoOrder = orderService.isDemoOrder(orderId);
        if (isDemoOrder && !demoRuntimeGate.isEnabled()) {
            return List.of();
        }

        double penaltyPerKm = settingsService.getNumber(PENALTY_KEY);

        // 2. Кандидаты
        List<Candidate> candidates = jdbc.query(
                CANDIDATES_SQL,
                (rs, i) -> new Candidate(
                        rs.getLong("user_id"),
                        rs.getInt("rating"),
                        rs.getDouble("lat"),
                        rs.getDouble("lon")),
                orderId, orderId);

        List<RankedDriver> result = new ArrayList<>();
        for (Candidate c : candidates) {
            // 3. Допуск по типу заказа
            if (!ratingLevelService.canTakeOrderType(c.rating(), order.type())) {
                continue;
            }
            // 4. Расстояние по дорогам до точки отправления
            double meters = roadRouteService.roadDistanceMeters(new Point(c.lat(), c.lon()), order.from());
            if (Double.isNaN(meters)) {
                continue;
            }
            double distanceKm = meters / 1000.0;
            if (distanceKm > ratingLevelService.getRadiusKm(c.rating())) {
                continue;
            }
            // 5. Баллы
            double score = c.rating() - distanceKm * penaltyPerKm;
            result.add(new RankedDriver(c.driverId(), c.rating(), distanceKm, score));
        }

        // 6. Сортировка: баллы по убыванию, потом ближе, потом меньший id
        Comparator<RankedDriver> order6 = Comparator
                .comparingDouble(RankedDriver::score).reversed()
                .thenComparingDouble(RankedDriver::distanceKm)
                .thenComparingLong(RankedDriver::driverId);
        result.sort(order6);
        return result;
    }
}
