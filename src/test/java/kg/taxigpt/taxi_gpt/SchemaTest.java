package kg.taxigpt.taxi_gpt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class SchemaTest {

    @Autowired
    private JdbcTemplate jdbc;

    // Все 14 таблиц, которые должна создать схема
    private static final List<String> TABLES = List.of(
            "users", "drivers", "zones", "shifts", "orders", "order_stops",
            "order_status_history", "offers", "reviews", "earnings",
            "notifications", "road_nodes", "road_edges", "settings");

    @Test
    void allTablesExist() {
        List<String> existing = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class);
        for (String t : TABLES) {
            assertTrue(existing.contains(t), "Нет таблицы: " + t);
        }
    }
}