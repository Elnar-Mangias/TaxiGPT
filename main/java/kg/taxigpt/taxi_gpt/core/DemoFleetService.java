package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.map.RoadGraph;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Provisions the fixed, explicitly DEMO-owned virtual driver fleet. */
@Service
public class DemoFleetService {

    public static final int FLEET_SIZE = 20;

    private static final String[] NAMES = {
            "Айбек Токтосунов", "Нурбек Асанов", "Бакыт Жээнбеков", "Эрлан Мамытов",
            "Руслан Исаков", "Данияр Омуров", "Марат Садыков", "Азизбек Кубатов",
            "Темирлан Абдраев", "Канат Беков", "Азамат Жолдошев", "Эмир Касымов",
            "Арсен Мусаев", "Нурсултан Алиев", "Самат Иманалиев", "Эльдар Шарипов",
            "Таалайбек Осмонов", "Болот Сыдыков", "Мирлан Кадыров", "Улан Турсунов"
    };

    private static final String[] VEHICLES = {
            "Toyota Prius", "Honda Fit", "Toyota Corolla", "Hyundai Accent", "Kia Rio",
            "Toyota Camry", "Nissan Note", "Honda Civic", "Hyundai Sonata", "Kia K5",
            "Toyota Aqua", "Nissan Tiida", "Volkswagen Polo", "Toyota Yaris", "Honda Accord",
            "Hyundai Elantra", "Kia Cerato", "Toyota Avensis", "Nissan Almera", "Skoda Rapid"
    };

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserService users;
    private final JdbcTemplate jdbc;
    private final RoadGraph roadGraph;

    public DemoFleetService(UserService users, JdbcTemplate jdbc, RoadGraph roadGraph) {
        this.users = users;
        this.jdbc = jdbc;
        this.roadGraph = roadGraph;
    }

    @Transactional
    public void ensureFleet() {
        List<Long> demoDriverIds = jdbc.query(
                "SELECT u.id FROM users u WHERE u.is_demo=true AND u.role='DRIVER' ORDER BY u.id",
                (rs, row) -> rs.getLong(1));
        if (demoDriverIds.size() > FLEET_SIZE) {
            throw new IllegalStateException("DEMO содержит больше 20 водителей; парк не будет изменён автоматически");
        }

        List<Point> positions = fleetPositions();
        for (int i = 0; i < FLEET_SIZE; i++) {
            String login = driverLogin(i + 1);
            int rating = 52 + (i * 13 % 49);
            long id = users.createDemoUserIfMissing(login, randomPassword(), Role.DRIVER,
                    NAMES[i], true);
            Integer profiles = jdbc.queryForObject("SELECT COUNT(*) FROM drivers WHERE user_id=?", Integer.class, id);
            if (profiles == null || profiles != 1) {
                throw new IllegalStateException("У DEMO-водителя отсутствует профиль: " + login);
            }
            Point point = positions.get(i);
            jdbc.update("UPDATE drivers SET rating=?, style='FREE', is_busy=false, is_online=true, lat=?, lon=? "
                            + "WHERE user_id=?",
                    rating, point.lat(), point.lon(), id);
        }

        long finalCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE is_demo=true AND role='DRIVER'", Long.class);
        if (finalCount != FLEET_SIZE) {
            throw new IllegalStateException("После подготовки DEMO-парка ожидалось ровно 20 водителей, получено " + finalCount);
        }
    }

    public static String vehicleForLogin(String login) {
        if (login == null || !login.matches("demo-driver-\\d{2}")) return null;
        int slot = Integer.parseInt(login.substring(login.length() - 2)) - 1;
        return slot >= 0 && slot < VEHICLES.length ? VEHICLES[slot] : null;
    }

    public static String driverLogin(int slot) {
        return String.format(Locale.ROOT, "demo-driver-%02d", slot);
    }

    private List<Point> fleetPositions() {
        List<RoadGraph.Edge> edges = roadGraph.snapshot().routableEdges();
        if (edges.isEmpty()) {
            throw new IllegalStateException("Нельзя создать DEMO-парк: дорожный граф не содержит доступных маршрутов");
        }
        int[] assignedEdges = new int[FLEET_SIZE];
        int[] countsPerEdge = new int[edges.size()];
        int[] indexWithinEdge = new int[FLEET_SIZE];
        for (int i = 0; i < FLEET_SIZE; i++) {
            int edgeIndex = (int) ((long) i * edges.size() / FLEET_SIZE);
            assignedEdges[i] = edgeIndex;
            indexWithinEdge[i] = countsPerEdge[edgeIndex]++;
        }
        List<Point> points = new ArrayList<>(FLEET_SIZE);
        for (int i = 0; i < FLEET_SIZE; i++) {
            int edgeIndex = assignedEdges[i];
            RoadGraph.Edge edge = edges.get(edgeIndex);
            double fraction = 0.18 + 0.64 * (indexWithinEdge[i] + 0.5) / countsPerEdge[edgeIndex];
            points.add(pointAlong(edge, fraction));
        }
        return points;
    }

    private static Point pointAlong(RoadGraph.Edge edge, double fraction) {
        double target = edge.geomLen * fraction;
        for (int i = 1; i < edge.shape.length; i++) {
            if (edge.cum[i] >= target) {
                double segment = edge.cum[i] - edge.cum[i - 1];
                double t = segment <= 0 ? 0 : (target - edge.cum[i - 1]) / segment;
                return new Point(
                        edge.shape[i - 1][0] + t * (edge.shape[i][0] - edge.shape[i - 1][0]),
                        edge.shape[i - 1][1] + t * (edge.shape[i][1] - edge.shape[i - 1][1]));
            }
        }
        double[] last = edge.shape[edge.shape.length - 1];
        return new Point(last[0], last[1]);
    }

    private static String randomPassword() {
        byte[] value = new byte[32];
        RANDOM.nextBytes(value);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
