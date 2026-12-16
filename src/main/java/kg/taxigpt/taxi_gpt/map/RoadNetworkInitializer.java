package kg.taxigpt.taxi_gpt.map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * При старте: если road_nodes пустая, грузим classpath:export.json.
 */
@Component
public class RoadNetworkInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RoadNetworkInitializer.class);

    private final JdbcTemplate jdbc;
    private final RoadNetworkService service;

    public RoadNetworkInitializer(JdbcTemplate jdbc, RoadNetworkService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM road_nodes", Integer.class);
        if (count != null && count > 0) {
            log.info("Дорожная сеть уже загружена ({} узлов), пропускаю", count);
            return;
        }
        if (!new ClassPathResource("export.json").exists()) {
            log.warn("Файл export.json не найден в resources, дорожная сеть не загружена");
            return;
        }
        RoadNetworkStats stats = service.loadRoadNetwork("classpath:export.json");
        log.info("Дорожная сеть загружена: {}", stats);
    }
}