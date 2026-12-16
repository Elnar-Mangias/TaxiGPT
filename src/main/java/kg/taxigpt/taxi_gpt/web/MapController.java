package kg.taxigpt.taxi_gpt.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kg.taxigpt.taxi_gpt.core.DemoRuntimeGate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Данные для карты: дороги (GeoJSON) и машины водителей
@RestController
@RequestMapping("/api/map")
public class MapController {

    // Односторонние участки + двусторонние только в одну сторону (from_node < to_node),
    // чтобы физическая дорога попала в ответ один раз
    private static final String ROADS_SQL =
            "SELECT e.street_name, e.is_oneway, e.shape::text AS shape, "
                    + "f.lat AS flat, f.lon AS flon, t.lat AS tlat, t.lon AS tlon "
                    + "FROM road_edges e "
                    + "JOIN road_nodes f ON f.id = e.from_node "
                    + "JOIN road_nodes t ON t.id = e.to_node "
                    + "WHERE e.is_oneway = true OR (e.is_oneway = false AND e.from_node < e.to_node) "
                    + "ORDER BY e.id";

    private static final String CARS_SQL =
            "SELECT d.user_id, u.login, u.name, u.is_demo, d.lat, d.lon, d.is_busy, d.rating "
                    + "FROM drivers d JOIN users u ON u.id = d.user_id "
                    + "WHERE d.is_online = true AND d.lat IS NOT NULL AND d.lon IS NOT NULL "
                    + "AND (? = true OR u.is_demo = false) "
                    + "ORDER BY d.user_id";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final DemoRuntimeGate demoRuntimeGate;

    // Кэш дорог: дороги не меняются, считаем один раз
    private Map<String, Object> roadsCache;

    public MapController(JdbcTemplate jdbc, ObjectMapper mapper, DemoRuntimeGate demoRuntimeGate) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.demoRuntimeGate = demoRuntimeGate;
    }

    @GetMapping("/roads")
    public synchronized Map<String, Object> roads() {
        if (roadsCache == null) {
            Map<String, Object> result = buildRoads();
            List<?> features = (List<?>) result.get("features");
            if (!features.isEmpty()) {
                roadsCache = result; // пустой результат не кэшируем
            }
            return result;
        }
        return roadsCache;
    }

    @GetMapping("/cars")
    public List<Map<String, Object>> cars() {
        // Каждый запрос читает базу заново
        return jdbc.query(CARS_SQL, (rs, i) -> {
            Map<String, Object> car = new LinkedHashMap<>();
            car.put("id", rs.getLong("user_id"));
            car.put("name", rs.getString("name"));
            car.put("lat", rs.getDouble("lat"));
            car.put("lon", rs.getDouble("lon"));
            car.put("busy", rs.getBoolean("is_busy"));
            car.put("rating", rs.getInt("rating"));
            boolean isDemo = rs.getBoolean("is_demo");
            car.put("isDemo", isDemo);
            car.put("vehicle", isDemo ? kg.taxigpt.taxi_gpt.core.DemoFleetService.vehicleForLogin(
                    rs.getString("login")) : null);
            return car;
        }, demoRuntimeGate.isEnabled());
    }

    private Map<String, Object> buildRoads() {
        List<Map<String, Object>> features = jdbc.query(ROADS_SQL, (rs, i) -> {
            List<List<Double>> coords = parseShape(rs.getString("shape"));
            if (coords.size() < 2) {
                // запасной вариант: прямая линия между узлами
                coords = new ArrayList<>();
                coords.add(List.of(rs.getDouble("flon"), rs.getDouble("flat")));
                coords.add(List.of(rs.getDouble("tlon"), rs.getDouble("tlat")));
            }
            Map<String, Object> geometry = new LinkedHashMap<>();
            geometry.put("type", "LineString");
            geometry.put("coordinates", coords);

            Map<String, Object> props = new LinkedHashMap<>();
            props.put("name", rs.getString("street_name")); // может быть null
            props.put("oneway", rs.getBoolean("is_oneway"));

            Map<String, Object> feature = new LinkedHashMap<>();
            feature.put("type", "Feature");
            feature.put("geometry", geometry);
            feature.put("properties", props);
            return feature;
        });
        Map<String, Object> collection = new LinkedHashMap<>();
        collection.put("type", "FeatureCollection");
        collection.put("features", features);
        return collection;
    }

    // shape хранится как [[lat, lon], ...], а в GeoJSON нужно [lon, lat]
    private List<List<Double>> parseShape(String json) {
        List<List<Double>> coords = new ArrayList<>();
        if (json == null) {
            return coords;
        }
        try {
            JsonNode root = mapper.readTree(json);
            for (JsonNode p : root) {
                if (p.isArray() && p.size() >= 2) {
                    coords.add(List.of(p.get(1).asDouble(), p.get(0).asDouble()));
                }
            }
        } catch (Exception e) {
            // битый JSON: вернём то, что успели разобрать
        }
        return coords;
    }
}
