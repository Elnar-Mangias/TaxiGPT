package kg.taxigpt.taxi_gpt.driver;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ZoneService {

    // Пост (зона)
    public record Zone(long id, String name, double lat, double lon) {
    }

    private final JdbcTemplate jdbc;

    public ZoneService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Все посты по порядку id
    public List<Zone> listZones() {
        return jdbc.query("select id, name, lat, lon from zones order by id",
                (rs, i) -> new Zone(rs.getLong("id"), rs.getString("name"),
                        rs.getDouble("lat"), rs.getDouble("lon")));
    }
}