package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Тесты на реальной дорожной сети из БД. */
@SpringBootTest
class RoadRouteServiceRealTest {

    private static final double LAT_MIN = 42.861;
    private static final double LAT_MAX = 42.888;
    private static final double LON_MIN = 74.594;
    private static final double LON_MAX = 74.631;

    @Autowired
    private RoadRouteService service;

    @Autowired
    private RoadGraph graph;

    private static Point randomPoint(Random r) {
        return new Point(LAT_MIN + r.nextDouble() * (LAT_MAX - LAT_MIN),
                LON_MIN + r.nextDouble() * (LON_MAX - LON_MIN));
    }

    private static double hav(Point a, Point b) {
        return RoadGraphBuilder.haversine(a.lat(), a.lon(), b.lat(), b.lon());
    }

    @Test
    void snapRandomPoints() {
        Random r = new Random(12345);
        for (int i = 0; i < 100; i++) {
            Point p = randomPoint(r);
            SnapResult s = service.snapToRoad(p.lat(), p.lon());
            assertTrue(s.shiftMeters() >= 0, "сдвиг отрицательный");
            assertTrue(s.shiftMeters() <= 600, "сдвиг больше 600 м: " + s.shiftMeters());
        }
    }

    @Test
    void randomPairs() {
        Random r = new Random(777);
        int found = 0;
        for (int i = 0; i < 50; i++) {
            Point a = randomPoint(r);
            Point b = randomPoint(r);
            SnapResult sa = service.snapToRoad(a.lat(), a.lon());
            SnapResult sb = service.snapToRoad(b.lat(), b.lon());
            Optional<Route> opt = service.shortestPath(a, b);
            if (opt.isEmpty()) {
                continue;
            }
            found++;
            Route route = opt.get();
            List<Point> pts = route.points();
            // путь не короче прямой между привязанными точками (минус 1 м)
            assertTrue(route.lengthM() >= hav(sa.point(), sb.point()) - 1.0);
            // первая и последняя точки это привязанные A' и B'
            assertTrue(hav(pts.get(0), sa.point()) < 0.01);
            assertTrue(hav(pts.get(pts.size() - 1), sb.point()) < 0.01);
            // длина равна сумме расстояний между соседними точками
            double sum = 0;
            for (int k = 1; k < pts.size(); k++) {
                sum += hav(pts.get(k - 1), pts.get(k));
            }
            assertEquals(sum, route.lengthM(), 0.5);
        }
        assertTrue(found >= 45, "путь найден только в " + found + " парах из 50");
    }

    @Test
    void fiftyPathsAreFast() {
        Random r = new Random(2024);
        List<Point[]> pairs = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            pairs.add(new Point[]{randomPoint(r), randomPoint(r)});
        }
        long t0 = System.nanoTime();
        for (Point[] p : pairs) {
            service.shortestPath(p[0], p[1]);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 5000, "50 путей заняли " + ms + " мс");
    }

    /** Печатает числа для доклада (ничего серьёзно не проверяет). */
    @Test
    void printStatistics() {
        RoadGraph.Snapshot g = graph.snapshot();
        Random r = new Random(555);
        List<Double> shifts = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Point p = randomPoint(r);
            shifts.add(service.snapToRoad(p.lat(), p.lon()).shiftMeters());
        }
        Collections.sort(shifts);
        double median = shifts.get(shifts.size() / 2);
        double max = shifts.get(shifts.size() - 1);
        long t0 = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            service.shortestPath(randomPoint(r), randomPoint(r));
        }
        double avgMs = (System.nanoTime() - t0) / 1_000_000.0 / 50;

        System.out.println(String.format(Locale.ROOT,
                "СТАТИСТИКА: узлов=%d, участков=%d, маршрутных участков=%d, "
                        + "узлов в сильносвязной части=%d, медианный сдвиг=%.1f м, "
                        + "максимальный сдвиг=%.1f м, среднее время пути=%.2f мс",
                g.nodeCount(), g.allEdges().size(), g.routableEdges().size(),
                g.componentSize(), median, max, avgMs));
        assertTrue(g.routableEdges().size() > 0);
    }
}