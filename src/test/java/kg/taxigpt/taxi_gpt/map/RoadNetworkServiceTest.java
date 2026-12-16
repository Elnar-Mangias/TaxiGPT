package kg.taxigpt.taxi_gpt.map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Тесты с реальным export.json и БД. @Transactional: после теста всё откатывается. */
@SpringBootTest
@Transactional
class RoadNetworkServiceTest {

    private static final String FILE = "classpath:export.json";

    @Autowired
    private RoadNetworkService service;

    @Autowired
    private JdbcTemplate jdbc;

    private int count(String sql) {
        Integer v = jdbc.queryForObject(sql, Integer.class);
        return v == null ? 0 : v;
    }

    @Test
    void realFileLoadsConsistentGraph() throws Exception {
        assertTrue(new ClassPathResource("export.json").exists(),
                "Положи export.json в src/main/resources");

        RoadNetworkStats s = service.loadRoadNetwork(FILE);
        System.out.println("RoadNetworkStats: " + s);

        // для информации: размеры главной части
        try (InputStream in = new ClassPathResource("export.json").getInputStream()) {
            RoadGraphBuilder.Result r = new RoadGraphBuilder().build(new ObjectMapper().readTree(in));
            System.out.println("Главная часть: слабосвязная = " + r.weakComponentSize()
                    + ", сильносвязная = " + r.strongComponentSize());
        }

        assertEquals(402, s.waysRead());
        assertTrue(s.nodesSaved() + s.nodesRemovedAsIslands() >= 458);
        assertTrue(s.edgesSaved() > s.nodesSaved());

        assertEquals(s.nodesSaved(), count("SELECT COUNT(*) FROM road_nodes"));
        assertEquals(s.edgesSaved(), count("SELECT COUNT(*) FROM road_edges"));
        assertEquals(0, count("SELECT COUNT(*) FROM road_edges WHERE length_m <= 0"));
        assertEquals(0, count("SELECT COUNT(*) FROM road_edges e "
                + "WHERE NOT EXISTS (SELECT 1 FROM road_nodes n WHERE n.id = e.from_node)"));
        assertEquals(0, count("SELECT COUNT(*) FROM road_edges e "
                + "WHERE NOT EXISTS (SELECT 1 FROM road_nodes n WHERE n.id = e.to_node)"));
    }

    @Test
    void repeatedLoadDoesNotChangeNumbers() {
        RoadNetworkStats first = service.loadRoadNetwork(FILE);
        int nodes = count("SELECT COUNT(*) FROM road_nodes");
        int edges = count("SELECT COUNT(*) FROM road_edges");

        RoadNetworkStats second = service.loadRoadNetwork(FILE);

        assertEquals(first, second);
        assertEquals(nodes, count("SELECT COUNT(*) FROM road_nodes"));
        assertEquals(edges, count("SELECT COUNT(*) FROM road_edges"));
    }
}