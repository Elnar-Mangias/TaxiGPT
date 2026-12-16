package kg.taxigpt.taxi_gpt.map;

import com.fasterxml.jackson.databind.ObjectMapper;
import kg.taxigpt.taxi_gpt.core.Point;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Тесты на маленьких графах (без БД). */
class RoadRouteServiceMiniTest {

    // ---------- Часть 1: граф, собранный вручную ----------
    // Схема: 1 -Main street- 2 -Main street- 3 ; 2 - 4 (двусторонние)
    // мост 4->13 (односторонний) пересекает Main street без общей точки
    // 3->6 односторонняя; 6->1 и 13->1 односторонние «возвратные»
    private static final double[] N1 = {42.8700, 74.6000};
    private static final double[] MID = {42.8700, 74.6010};
    private static final double[] N2 = {42.8700, 74.6020};
    private static final double[] N3 = {42.8700, 74.6040};
    private static final double[] N4 = {42.8690, 74.6030};
    private static final double[] N6 = {42.8710, 74.6040};
    private static final double[] N13 = {42.8710, 74.6030};

    private final Map<Long, Double> lens = new HashMap<>();
    private final List<RoadGraph.EdgeRow> edges = new ArrayList<>();
    private RoadRouteService svc;

    @BeforeEach
    void setUp() {
        lens.clear();
        edges.clear();
        road(1, 1, 2, false, "Main street", N1, MID, N2);      // id 1 и 2
        road(3, 2, 3, false, "Main street", N2, N3);           // id 3 и 4
        road(5, 2, 4, false, "Side street", N2, N4);           // id 5 и 6
        road(7, 4, 13, true, "Bridge", N4, N13);               // мост
        road(8, 3, 6, true, "One way street", N3, N6);         // односторонняя 3->6
        road(9, 6, 1, true, "Return street", N6, N1);          // возврат 6->1
        road(10, 13, 1, true, "Return street 2", N13, N1);     // возврат 13->1
        List<RoadGraph.NodeRow> nodes = List.of(
                new RoadGraph.NodeRow(1, N1[0], N1[1]),
                new RoadGraph.NodeRow(2, N2[0], N2[1]),
                new RoadGraph.NodeRow(3, N3[0], N3[1]),
                new RoadGraph.NodeRow(4, N4[0], N4[1]),
                new RoadGraph.NodeRow(6, N6[0], N6[1]),
                new RoadGraph.NodeRow(13, N13[0], N13[1]));
        svc = new RoadRouteService(new RoadGraph(nodes, edges));
    }

    @Test
    void snapNearMiddleOfMainStreet() {
        SnapResult s = svc.snapToRoad(42.8701, 74.6010);
        assertEquals(0, hav(s.point().lat(), s.point().lon(), MID[0], MID[1]), 1.0);
        assertEquals(hav(42.8701, 74.6010, MID[0], MID[1]), s.shiftMeters(), 1.0);
        assertEquals(1L, s.edgeId());                         // из пары 1/2 берётся меньший id
        assertEquals(lens.get(1L) / 2, s.alongEdgeMeters(), 1.0);
    }

    @Test
    void pathBetweenNodesGoesAlongRoad() {
        Route r = svc.shortestPath(pt(N1), pt(N2)).orElseThrow();
        assertEquals(lens.get(1L), r.lengthM(), 0.5);
        assertEquals(3, r.points().size());                   // N1, MID, N2
        assertTrue(passesNear(r, MID));
    }

    @Test
    void oneWayStreetIsRespected() {
        Route r36 = svc.shortestPath(pt(N3), pt(N6)).orElseThrow();
        assertEquals(lens.get(8L), r36.lengthM(), 0.5);

        // обратно по односторонней нельзя: едем в обход 6->1->2->3
        Route r63 = svc.shortestPath(pt(N6), pt(N3)).orElseThrow();
        double expected = lens.get(9L) + lens.get(1L) + lens.get(3L);
        assertEquals(expected, r63.lengthM(), 0.5);
        assertTrue(r63.lengthM() > 2 * lens.get(8L));
    }
    @Test
    void noPathWhenGraphHasNoCycles() {
        // цепочка односторонних дорог без цикла: маршрутных участков нет
        List<RoadGraph.NodeRow> nodes = List.of(
                new RoadGraph.NodeRow(1, N1[0], N1[1]),
                new RoadGraph.NodeRow(2, N2[0], N2[1]),
                new RoadGraph.NodeRow(3, N3[0], N3[1]));
        List<RoadGraph.EdgeRow> es = List.of(
                new RoadGraph.EdgeRow(1, 1, 2, hav(N1, N2), new double[][]{N1, N2}, "a", true),
                new RoadGraph.EdgeRow(2, 2, 3, hav(N2, N3), new double[][]{N2, N3}, "b", true));
        RoadRouteService s = new RoadRouteService(new RoadGraph(nodes, es));
        Optional<Route> r = s.shortestPath(pt(N1), pt(N3));
        assertTrue(r.isEmpty());
        assertTrue(Double.isNaN(s.roadDistanceMeters(pt(N1), pt(N3))));
    }

    @Test
    void bridgeDoesNotConnectWithoutSharedPoint() {
        Route r = svc.shortestPath(pt(N1), pt(N13)).orElseThrow();
        double expected = lens.get(1L) + lens.get(5L) + lens.get(7L);   // 1-2, 2-4, 4-13
        assertEquals(expected, r.lengthM(), 0.5);
        assertTrue(passesNear(r, N2));
        assertTrue(passesNear(r, N4));
    }

    @Test
    void pointsOnSameEdgeGiveShortDirectPath() {
        Point a = new Point(42.8700, 74.6004);
        Point b = new Point(42.8700, 74.6016);
        Route r = svc.shortestPath(a, b).orElseThrow();
        assertEquals(hav(a.lat(), a.lon(), b.lat(), b.lon()), r.lengthM(), 0.5);
        assertEquals(3, r.points().size());                   // A', MID, B'
        Route back = svc.shortestPath(b, a).orElseThrow();    // обратно по двусторонней
        assertEquals(r.lengthM(), back.lengthM(), 0.01);
    }

    @Test
    void twoWayRoadHasSameLengthBothDirections() {
        Point a = new Point(42.8699, 74.6015);
        Point b = new Point(42.8696, 74.6026);
        double ab = svc.roadDistanceMeters(a, b);
        double ba = svc.roadDistanceMeters(b, a);
        assertTrue(ab > 0);
        assertEquals(ab, ba, 0.01);
    }

    @Test
    void routePointsLieOnRoad() {
        List<Route> routes = new ArrayList<>();
        routes.add(svc.shortestPath(pt(N1), pt(N13)).orElseThrow());
        routes.add(svc.shortestPath(pt(N6), pt(N3)).orElseThrow());
        routes.add(svc.shortestPath(new Point(42.8699, 74.6015), new Point(42.8696, 74.6026))
                .orElseThrow());
        for (Route r : routes) {
            for (Point p : r.points()) {
                assertTrue(svc.snapToRoad(p.lat(), p.lon()).shiftMeters() < 0.5);
            }
        }
    }

    // ---------- Часть 2: настоящий mini-roads.json через RoadGraphBuilder ----------
    // В файле: Main street 1-2-3, Cross street 4-2-5, односторонняя 3->6 (6 тупик),
    // Bend street 5-12, мост 4-13 (двусторонний!), остров 20-23 (отбрасывается),
    // петля 6-40-41-6 (пропускается). Сильносвязная часть: узлы 1,2,3,4,5,12,13.
    @Nested
    class FromMiniRoadsJson {

        private RoadGraphBuilder.Result res;
        private RoadGraph fileGraph;
        private RoadRouteService fsvc;

        @BeforeEach
        void loadFile() throws Exception {
            try (InputStream in = getClass().getResourceAsStream("/mini-roads.json")) {
                assertNotNull(in, "нет файла src/test/resources/mini-roads.json");
                res = new RoadGraphBuilder().build(new ObjectMapper().readTree(in));
            }
            List<RoadGraph.NodeRow> nodes = new ArrayList<>();
            for (RoadGraphBuilder.GraphNode n : res.nodes()) {
                nodes.add(new RoadGraph.NodeRow(n.id(), n.lat(), n.lon()));
            }
            List<RoadGraph.EdgeRow> rows = new ArrayList<>();
            long id = 1; // как bigserial в БД: нумеруем по порядку
            for (RoadGraphBuilder.GraphEdge e : res.edges()) {
                rows.add(new RoadGraph.EdgeRow(id++, e.fromNode(), e.toNode(), e.lengthM(),
                        e.shape().toArray(new double[0][]), e.streetName(), e.oneway()));
            }
            fileGraph = new RoadGraph(nodes, rows);
            fsvc = new RoadRouteService(fileGraph);
        }

        // координаты узла по его номеру
        private double[] c(long nodeId) {
            for (RoadGraphBuilder.GraphNode n : res.nodes()) {
                if (n.id() == nodeId) {
                    return new double[]{n.lat(), n.lon()};
                }
            }
            throw new IllegalStateException("нет узла " + nodeId);
        }

        private int index(long from, long to) {
            for (int i = 0; i < res.edges().size(); i++) {
                RoadGraphBuilder.GraphEdge e = res.edges().get(i);
                if (e.fromNode() == from && e.toNode() == to) {
                    return i;
                }
            }
            throw new IllegalStateException("нет участка " + from + "->" + to);
        }

        private long idOf(long from, long to) {
            return index(from, to) + 1;
        }

        private double lenOf(long from, long to) {
            return res.edges().get(index(from, to)).lengthM();
        }

        @Test
        void snapNearMiddleOfMainStreet() {
            SnapResult s = fsvc.snapToRoad(42.8701, 74.5905);
            assertEquals(0, hav(s.point().lat(), s.point().lon(), 42.870, 74.5905), 1.0);
            assertEquals(hav(42.8701, 74.5905, 42.870, 74.5905), s.shiftMeters(), 1.0);
            assertEquals(idOf(1, 2), s.edgeId());              // из пары берётся меньший id
            assertEquals(lenOf(1, 2) / 2, s.alongEdgeMeters(), 1.0);
        }

        @Test
        void pathAlongMainStreet() {
            Route r = fsvc.shortestPath(pt(c(1)), pt(c(3))).orElseThrow();
            assertEquals(lenOf(1, 2) + lenOf(2, 3), r.lengthM(), 0.5);
            assertEquals(3, r.points().size());                // 1, 2, 3
            assertTrue(passesNear(r, c(2)));
        }

        @Test
        void oneWayDeadEndIsNotRoutable() {
            // узел 6 — тупик односторонней 3->6, в сильносвязную часть он не входит
            RoadGraph.Snapshot g = fileGraph.snapshot();
            assertEquals(res.strongComponentSize(), g.componentSize());
            assertEquals(res.edges().size() - 1, g.routableEdges().size());
            assertFalse(g.edgeById(idOf(3, 6)).isRoutable());

            // точка в узле 6 привязывается к ближайшей маршрутной дороге (узел 3)
            SnapResult s = fsvc.snapToRoad(c(6)[0], c(6)[1]);
            assertEquals(hav(c(6), c(3)), s.shiftMeters(), 1.0);

            // поэтому в тупик по односторонней улице путь не строится
            Route r36 = fsvc.shortestPath(pt(c(3)), pt(c(6))).orElseThrow();
            assertEquals(0, r36.lengthM(), 0.5);
            Point last = r36.points().get(r36.points().size() - 1);
            assertTrue(hav(last.lat(), last.lon(), c(3)[0], c(3)[1]) < 0.5);
        }

        @Test
        void bridgeDoesNotConnectWithoutSharedPoint() {
            Route r = fsvc.shortestPath(pt(c(1)), pt(c(13))).orElseThrow();
            double expected = lenOf(1, 2) + lenOf(2, 4) + lenOf(4, 13);
            assertEquals(expected, r.lengthM(), 0.5);
            assertTrue(passesNear(r, c(2)));
            assertTrue(passesNear(r, c(4)));
        }

        @Test
        void pointsOnSameEdgeGiveShortDirectPath() {
            Point a = new Point(42.870, 74.5903);
            Point b = new Point(42.870, 74.5907);
            Route r = fsvc.shortestPath(a, b).orElseThrow();
            assertEquals(hav(a.lat(), a.lon(), b.lat(), b.lon()), r.lengthM(), 0.5);
            assertEquals(2, r.points().size());                // только A' и B'
            Route back = fsvc.shortestPath(b, a).orElseThrow();
            assertEquals(r.lengthM(), back.lengthM(), 0.01);
        }
        @Test
        void twoWayRoadHasSameLengthBothDirections() {
            Point a = new Point(42.8701, 74.5905);             // Main street
            Point b = new Point(42.8715, 74.5918);             // Bend street
            double ab = fsvc.roadDistanceMeters(a, b);
            double ba = fsvc.roadDistanceMeters(b, a);
            assertTrue(ab > 0);
            assertEquals(ab, ba, 0.01);
        }

        @Test
        void routePointsLieOnRoad() {
            List<Route> routes = new ArrayList<>();
            routes.add(fsvc.shortestPath(pt(c(1)), pt(c(13))).orElseThrow());
            routes.add(fsvc.shortestPath(pt(c(12)), pt(c(1))).orElseThrow());
            routes.add(fsvc.shortestPath(new Point(42.8701, 74.5905), new Point(42.8715, 74.5918))
                    .orElseThrow());
            for (Route r : routes) {
                for (Point p : r.points()) {
                    assertTrue(fsvc.snapToRoad(p.lat(), p.lon()).shiftMeters() < 0.5);
                }
            }
        }
    }

    // ---------- вспомогательное ----------

    private void road(long id, long from, long to, boolean oneway, String name, double[]... pts) {
        addEdge(id, from, to, oneway, name, pts);
        if (!oneway) {
            double[][] rev = new double[pts.length][];
            for (int i = 0; i < pts.length; i++) {
                rev[i] = pts[pts.length - 1 - i];
            }
            addEdge(id + 1, to, from, false, name, rev);
        }
    }

    private void addEdge(long id, long from, long to, boolean oneway, String name, double[][] pts) {
        double len = 0;
        for (int i = 1; i < pts.length; i++) {
            len += hav(pts[i - 1], pts[i]);
        }
        lens.put(id, len);
        edges.add(new RoadGraph.EdgeRow(id, from, to, len, pts, name, oneway));
    }

    private static double hav(double[] a, double[] b) {
        return RoadGraphBuilder.haversine(a[0], a[1], b[0], b[1]);
    }

    private static double hav(double la1, double lo1, double la2, double lo2) {
        return RoadGraphBuilder.haversine(la1, lo1, la2, lo2);
    }

    private static Point pt(double[] a) {
        return new Point(a[0], a[1]);
    }

    private static boolean passesNear(Route r, double[] target) {
        for (Point p : r.points()) {
            if (hav(p.lat(), p.lon(), target[0], target[1]) < 0.5) {
                return true;
            }
        }
        return false;
    }
}
