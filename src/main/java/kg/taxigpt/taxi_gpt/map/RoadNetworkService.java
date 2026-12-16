package kg.taxigpt.taxi_gpt.map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * Загрузка дорожной сети из export.json в таблицы road_nodes и road_edges.
 */
@Service
public class RoadNetworkService {

    private final JdbcTemplate jdbc;
    private final ResourceLoader resourceLoader;
    private final ObjectMapper mapper = new ObjectMapper();
    private final RoadGraphBuilder builder = new RoadGraphBuilder();

    public RoadNetworkService(JdbcTemplate jdbc, ResourceLoader resourceLoader) {
        this.jdbc = jdbc;
        this.resourceLoader = resourceLoader;
    }

    /**
     * filePath: «classpath:export.json» или обычный путь к файлу.
     * Всё в одной транзакции, повторный вызов безопасен.
     */
    @Transactional
    public RoadNetworkStats loadRoadNetwork(String filePath) {
        RoadGraphBuilder.Result g = builder.build(readJson(filePath));

        // сначала чистим старое: участки, потом узлы (из-за внешних ключей)
        jdbc.update("DELETE FROM road_edges");
        jdbc.update("DELETE FROM road_nodes");

        List<Object[]> nodeRows = new ArrayList<>();
        for (RoadGraphBuilder.GraphNode n : g.nodes()) {
            nodeRows.add(new Object[]{n.id(), n.lat(), n.lon()});
        }
        jdbc.batchUpdate("INSERT INTO road_nodes(id, lat, lon) VALUES (?, ?, ?)",
                nodeRows, new int[]{Types.BIGINT, Types.DOUBLE, Types.DOUBLE});

        List<Object[]> edgeRows = new ArrayList<>();
        for (RoadGraphBuilder.GraphEdge e : g.edges()) {
            String name = e.streetName();
            if (name != null && name.length() > 200) {
                name = name.substring(0, 200); // колонка varchar(200)
            }
            edgeRows.add(new Object[]{e.fromNode(), e.toNode(), e.lengthM(),
                    shapeToJson(e), name, e.oneway()});
        }
        jdbc.batchUpdate("INSERT INTO road_edges(from_node, to_node, length_m, shape, street_name, is_oneway) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?)",
                edgeRows, new int[]{Types.BIGINT, Types.BIGINT, Types.DOUBLE,
                        Types.VARCHAR, Types.VARCHAR, Types.BOOLEAN});

        return new RoadNetworkStats(g.waysRead(), g.nodes().size(), g.edges().size(),
                g.nodesRemovedAsIslands(), g.edgesSkipped());
    }

    private String shapeToJson(RoadGraphBuilder.GraphEdge e) {
        try {
            return mapper.writeValueAsString(e.shape()); // [[lat, lon], ...]
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось собрать shape", ex);
        }
    }

    private JsonNode readJson(String filePath) {
        Resource res = filePath.startsWith("classpath:")
                ? resourceLoader.getResource(filePath)
                : new FileSystemResource(filePath);
        if (!res.exists()) {
            throw new IllegalArgumentException("Файл не найден: " + filePath);
        }
        try (InputStream in = res.getInputStream()) {
            return mapper.readTree(in);
        } catch (IOException ex) {
            throw new UncheckedIOException("Не удалось прочитать " + filePath, ex);
        }
    }
}