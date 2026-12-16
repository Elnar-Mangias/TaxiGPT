package kg.taxigpt.taxi_gpt.map;

import com.fasterxml.jackson.databind.ObjectMapper;
import kg.taxigpt.taxi_gpt.map.RoadGraphBuilder.GraphEdge;
import kg.taxigpt.taxi_gpt.map.RoadGraphBuilder.GraphNode;
import kg.taxigpt.taxi_gpt.map.RoadGraphBuilder.Result;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Тесты чистой логики на mini-roads.json (без базы). */
class RoadGraphBuilderTest {

    private static Result build() throws Exception {
        try (InputStream in = RoadGraphBuilderTest.class.getResourceAsStream("/mini-roads.json")) {
            assertNotNull(in, "Нет src/test/resources/mini-roads.json");
            return new RoadGraphBuilder().build(new ObjectMapper().readTree(in));
        }
    }

    private static GraphEdge edge(Result r, long from, long to) {
        return r.edges().stream()
                .filter(e -> e.fromNode() == from && e.toNode() == to)
                .findFirst().orElse(null);
    }

    private static Set<Long> nodeIds(Result r) {
        return r.nodes().stream().map(GraphNode::id).collect(Collectors.toSet());
    }

    @Test
    void haversineKnownPairs() {
        // 1 градус по экватору и по меридиану ≈ 111195 м
        double d1 = RoadGraphBuilder.haversine(0, 0, 0, 1);
        double d2 = RoadGraphBuilder.haversine(42, 74, 43, 74);
        assertEquals(111195, d1, 111195 * 0.01);
        assertEquals(111195, d2, 111195 * 0.01);
    }

    @Test
    void totals() throws Exception {
        Result r = build();
        assertEquals(9, r.waysRead());
        assertEquals(Set.of(1L, 2L, 3L, 4L, 5L, 6L, 12L, 13L), nodeIds(r));
        assertEquals(13, r.edges().size());
        assertEquals(4, r.nodesRemovedAsIslands());
        assertEquals(1, r.edgesSkipped()); // петля way 9
        assertEquals(8, r.weakComponentSize());
        assertEquals(7, r.strongComponentSize()); // узел 6 достижим только в одну сторону
    }

    @Test
    void intersectionCutsBothRoads() throws Exception {
        Result r = build();
        assertTrue(nodeIds(r).contains(2L));
        for (long[] p : new long[][]{{1, 2}, {2, 1}, {2, 3}, {3, 2}, {4, 2}, {2, 4}, {2, 5}, {5, 2}}) {
            GraphEdge e = edge(r, p[0], p[1]);
            assertNotNull(e, "нет участка " + p[0] + "->" + p[1]);
            assertFalse(e.oneway());
            assertTrue(e.lengthM() > 0);
        }
        assertEquals("Main street", edge(r, 1, 2).streetName());
    }

    @Test
    void oneWayGivesSingleEdge() throws Exception {
        Result r = build();
        List<GraphEdge> between = r.edges().stream()
                .filter(e -> (e.fromNode() == 3 && e.toNode() == 6) || (e.fromNode() == 6 && e.toNode() == 3))
                .toList();
        assertEquals(1, between.size());
        assertEquals(3, between.get(0).fromNode());
        assertEquals(6, between.get(0).toNode());
        assertTrue(between.get(0).oneway());
    }

    @Test
    void bridgeWithoutSharedPointIsNotIntersection() throws Exception {
        Result r = build();
        // мост [4,13] геометрически пересекает Main street, но общей точки нет
        assertNull(edge(r, 1, 3), "Main street должна резаться только в узле 2");
        assertNull(edge(r, 3, 1));
        long bridgeEdges = r.edges().stream()
                .filter(e -> e.fromNode() == 13 || e.toNode() == 13).count();
        assertEquals(2, bridgeEdges); // только 4<->13
        assertNotNull(edge(r, 4, 13));
        assertNotNull(edge(r, 13, 4));
    }

    @Test
    void islandIsRemoved() throws Exception {
        Result r = build();
        for (long id : new long[]{20, 21, 22, 23}) {
            assertFalse(nodeIds(r).contains(id));
        }
        assertTrue(r.edges().stream().noneMatch(e -> e.fromNode() >= 20 && e.fromNode() <= 23));
    }
    @Test
    void bendKeepsAllShapePoints() throws Exception {
        Result r = build();
        GraphEdge e = edge(r, 5, 12);
        assertNotNull(e);
        assertEquals(4, e.shape().size());
        assertArrayEquals(new double[]{42.871, 74.591}, e.shape().get(0));
        assertArrayEquals(new double[]{42.872, 74.593}, e.shape().get(3));

        double sum = 0;
        for (int i = 1; i < e.shape().size(); i++) {
            double[] a = e.shape().get(i - 1);
            double[] b = e.shape().get(i);
            sum += RoadGraphBuilder.haversine(a[0], a[1], b[0], b[1]);
        }
        double direct = RoadGraphBuilder.haversine(42.871, 74.591, 42.872, 74.593);
        assertEquals(sum, e.lengthM(), 1e-6);
        assertTrue(e.lengthM() > direct * 1.2);

        // обратный участок: shape развёрнут
        GraphEdge back = edge(r, 12, 5);
        assertNotNull(back);
        assertArrayEquals(new double[]{42.872, 74.593}, back.shape().get(0));
        assertFalse(back.oneway());
    }

    @Test
    void reverseOnewayAndRoundabout() throws Exception {
        String json = """
                {"elements":[
                 {"type":"way","id":1,"nodes":[1,2],
                  "geometry":[{"lat":42.0,"lon":74.0},{"lat":42.0,"lon":74.001}],
                  "tags":{"highway":"residential","oneway":"-1"}},
                 {"type":"way","id":2,"nodes":[2,3],
                  "geometry":[{"lat":42.0,"lon":74.001},{"lat":42.001,"lon":74.001}],
                  "tags":{"highway":"residential","junction":"roundabout"}}
                ]}""";
        Result r = new RoadGraphBuilder().build(new ObjectMapper().readTree(json));
        assertEquals(2, r.edges().size());
        GraphEdge rev = edge(r, 2, 1); // oneway=-1: против порядка точек
        assertNotNull(rev);
        assertTrue(rev.oneway());
        assertArrayEquals(new double[]{42.0, 74.001}, rev.shape().get(0));
        GraphEdge round = edge(r, 2, 3); // кольцо без oneway: один участок вперёд
        assertNotNull(round);
        assertTrue(round.oneway());
    }
}