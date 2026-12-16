package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ZoneInitializer implements ApplicationRunner {

    // Примерные координаты 5 постов
    private static final double[][] POINTS = {
            {42.8745, 74.6125},
            {42.8820, 74.6050},
            {42.8820, 74.6200},
            {42.8680, 74.6050},
            {42.8680, 74.6200}
    };

    private final JdbcTemplate jdbc;
    private final RoadRouteService roads;

    public ZoneInitializer(JdbcTemplate jdbc, RoadRouteService roads) {
        this.jdbc = jdbc;
        this.roads = roads;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Integer count = jdbc.queryForObject("select count(*) from zones", Integer.class);
        if (count != null && count > 0) {
            return; // зоны уже есть, второй раз не создаём
        }
        for (int i = 0; i < POINTS.length; i++) {
            // Привязываем точку к дороге и сохраняем привязанную
            var snap = roads.snapToRoad(POINTS[i][0], POINTS[i][1]);
            jdbc.update("insert into zones (name, lat, lon) values (?, ?, ?)",
                    "Пост " + (i + 1), snap.point().lat(), snap.point().lon());
        }
    }
}