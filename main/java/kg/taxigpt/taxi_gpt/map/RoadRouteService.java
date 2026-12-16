package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;

/** Привязка точек к дорогам и кратчайшие пути по дорожной сети. */
@Service
public class RoadRouteService {

    private static final double M_PER_DEG = Math.PI / 180.0 * 6_371_000.0;
    private static final double EPS = 1e-6;      // допуск по длине вдоль участка, м
    private static final double SAME = 1e-11;    // допуск равенства точек, градусы

    private final RoadGraph graph;

    public RoadRouteService(RoadGraph graph) {
        this.graph = graph;
    }

    /** Ближайшая точка на маршрутных участках. */
    public SnapResult snapToRoad(double lat, double lon) {
        return snap(graph.snapshot(), lat, lon);
    }

    /** Кратчайший путь по дорогам между привязанными точками. */
    public Optional<Route> shortestPath(Point a, Point b) {
        RoadGraph.Snapshot g = graph.snapshot();
        if (g.routableEdges().isEmpty()) {
            return Optional.empty();
        }
        SnapResult sa = snap(g, a.lat(), a.lon());
        SnapResult sb = snap(g, b.lat(), b.lon());
        RoadGraph.Edge ea = g.edgeById(sa.edgeId());
        RoadGraph.Edge eb = g.edgeById(sb.edgeId());
        double sA = sa.alongEdgeMeters();
        double sB = sb.alongEdgeMeters();

        // Дейкстра по узлам, стартуем из концов участка точки A
        int n = g.nodeCount();
        double[] dist = new double[n];
        Arrays.fill(dist, Double.POSITIVE_INFINITY);
        RoadGraph.Edge[] prev = new RoadGraph.Edge[n];
        byte[] init = new byte[n]; // 1 = старт вперёд (в конец участка), 2 = старт назад (в начало)
        PriorityQueue<Item> pq = new PriorityQueue<>(Comparator.comparingDouble(Item::d));

        double toEnd = ea.geomLen - sA;
        if (toEnd < dist[ea.to]) {
            dist[ea.to] = toEnd;
            init[ea.to] = 1;
            pq.add(new Item(ea.to, toEnd));
        }
        if (!ea.oneway && sA < dist[ea.from]) {
            dist[ea.from] = sA;
            init[ea.from] = 2;
            pq.add(new Item(ea.from, sA));
        }
        while (!pq.isEmpty()) {
            Item cur = pq.poll();
            if (cur.d() > dist[cur.node()]) {
                continue;
            }
            for (RoadGraph.Edge e : g.routableOut(cur.node())) {
                double nd = cur.d() + e.lengthM;
                if (nd < dist[e.to]) {
                    dist[e.to] = nd;
                    prev[e.to] = e;
                    init[e.to] = 0;
                    pq.add(new Item(e.to, nd));
                }
            }
        }

        // варианты: напрямую по одному участку или через узлы
        double bestLen = Double.POSITIVE_INFINITY;
        int mode = 0; // 1 прямо, 2 заезд с начала участка B, 3 заезд с конца участка B
        if (ea == eb) {
            if (sB >= sA) {
                bestLen = sB - sA;
                mode = 1;
            } else if (!ea.oneway) {
                bestLen = sA - sB;
                mode = 1;
            }
        }
        double via1 = dist[eb.from] + sB;
        if (via1 < bestLen) {
            bestLen = via1;
            mode = 2;
        }
        if (!eb.oneway) {
            double via2 = dist[eb.to] + (eb.geomLen - sB);
            if (via2 < bestLen) {
                bestLen = via2;
                mode = 3;
            }
        }
        if (mode == 0 || Double.isInfinite(bestLen)) {
            return Optional.empty();
        }

        // сборка точек маршрута
        List<Point> pts = new ArrayList<>();
        add(pts, sa.point().lat(), sa.point().lon());
        if (mode == 1) {
            if (sB >= sA) {
                addRange(pts, ea, sA + EPS, sB - EPS, true);
            } else {
                addRange(pts, ea, sB + EPS, sA - EPS, false);
            }
        } else {
            int endNode = (mode == 2) ? eb.from : eb.to;
            ArrayDeque<RoadGraph.Edge> chain = new ArrayDeque<>();
            int v = endNode;
            while (prev[v] != null) {
                chain.addFirst(prev[v]);
                v = prev[v].from;
            }
            if (init[v] == 1) {
                addRange(pts, ea, sA + EPS, ea.geomLen, true);
            } else {
                addRange(pts, ea, 0, sA - EPS, false);
            }
            for (RoadGraph.Edge e : chain) {
                addRange(pts, e, 0, e.geomLen, true);
            }
            if (mode == 2) {
                addRange(pts, eb, 0, sB - EPS, true);
            } else {
                addRange(pts, eb, sB + EPS, eb.geomLen, false);
            }
        }
        add(pts, sb.point().lat(), sb.point().lon());

        double len = 0;
        for (int i = 1; i < pts.size(); i++) {
            Point p = pts.get(i - 1);
            Point q = pts.get(i);
            len += RoadGraphBuilder.haversine(p.lat(), p.lon(), q.lat(), q.lon());
        }
        return Optional.of(new Route(len, List.copyOf(pts)));
    }

    /** Длина кратчайшего пути или NaN, если пути нет. */
    public double roadDistanceMeters(Point a, Point b) {
        return shortestPath(a, b).map(Route::lengthM).orElse(Double.NaN);
    }

    // ---------- привязка ----------

    private static SnapResult snap(RoadGraph.Snapshot g, double lat, double lon) {
        List<RoadGraph.Edge> edges = g.routableEdges();
        if (edges.isEmpty()) {
            throw new IllegalStateException("В графе нет маршрутных участков");
        }
        double ky = M_PER_DEG;
        double kx = M_PER_DEG * Math.cos(Math.toRadians(lat));
        RoadGraph.Edge bestE = null;
        int bestI = 0;
        double bestT = 0;
        double bestD2 = Double.MAX_VALUE;

        for (RoadGraph.Edge e : edges) {
            // из пары «близнецов» берём только участок с меньшим id
            if (e.twin() != null && e.twin().id < e.id) {
                continue;
            }
            double[][] sh = e.shape;
            double ax = (sh[0][1] - lon) * kx;
            double ay = (sh[0][0] - lat) * ky;
            for (int i = 0; i + 1 < sh.length; i++) {
                double bx = (sh[i + 1][1] - lon) * kx;
                double by = (sh[i + 1][0] - lat) * ky;
                double dx = bx - ax;
                double dy = by - ay;
                double l2 = dx * dx + dy * dy;
                double t = 0;
                if (l2 > 0) {
                    t = -(ax * dx + ay * dy) / l2;
                    if (t < 0) {
                        t = 0;
                    } else if (t > 1) {
                        t = 1;
                    }
                }
                double px = ax + t * dx;
                double py = ay + t * dy;
                double d2 = px * px + py * py;
                if (d2 < bestD2 - 1e-9
                        || (d2 <= bestD2 + 1e-9 && bestE != null && e.id < bestE.id)) {
                    bestD2 = d2;
                    bestE = e;
                    bestI = i;
                    bestT = t;
                }
                ax = bx;
                ay = by;
            }
        }

        double[][] sh = bestE.shape;
        double lat0 = sh[bestI][0];
        double lon0 = sh[bestI][1];
        double pl = lat0 + bestT * (sh[bestI + 1][0] - lat0);
        double pn = lon0 + bestT * (sh[bestI + 1][1] - lon0);
        double shift = RoadGraphBuilder.haversine(lat, lon, pl, pn);
        double along = Math.min(bestE.cum[bestI] + RoadGraphBuilder.haversine(lat0, lon0, pl, pn),
                bestE.geomLen);
        return new SnapResult(new Point(pl, pn), shift, bestE.id, along);
    }

    // ---------- вспомогательное ----------

    private record Item(int node, double d) {
    }
    /** Добавить точку, если она не дублирует предыдущую. */
    private static void add(List<Point> pts, double lat, double lon) {
        if (!pts.isEmpty()) {
            Point l = pts.get(pts.size() - 1);
            if (Math.abs(l.lat() - lat) < SAME && Math.abs(l.lon() - lon) < SAME) {
                return;
            }
        }
        pts.add(new Point(lat, lon));
    }

    /** Добавить вершины shape, у которых расстояние вдоль участка в [lo, hi]. */
    private static void addRange(List<Point> pts, RoadGraph.Edge e, double lo, double hi,
                                 boolean asc) {
        int n = e.shape.length;
        if (asc) {
            for (int i = 0; i < n; i++) {
                if (e.cum[i] >= lo && e.cum[i] <= hi) {
                    add(pts, e.shape[i][0], e.shape[i][1]);
                }
            }
        } else {
            for (int i = n - 1; i >= 0; i--) {
                if (e.cum[i] >= lo && e.cum[i] <= hi) {
                    add(pts, e.shape[i][0], e.shape[i][1]);
                }
            }
        }
    }
}