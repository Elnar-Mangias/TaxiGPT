package kg.taxigpt.taxi_gpt.map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Дорожный граф в памяти: лениво читается из БД, находит сильносвязную часть. */
@Component
public class RoadGraph {

    /** Узел (для конструктора без БД). */
    public record NodeRow(long id, double lat, double lon) {
    }

    /** Участок (для конструктора без БД). shape: массив пар [lat, lon]. */
    public record EdgeRow(long id, long fromNode, long toNode, double lengthM,
                          double[][] shape, String streetName, boolean oneway) {
    }

    /** Участок дороги в памяти. */
    public static final class Edge {
        public final long id;
        public final int from;          // индекс узла начала
        public final int to;            // индекс узла конца
        public final double lengthM;    // длина из БД
        public final double[][] shape;  // точки [lat, lon]
        public final double[] cum;      // накопленная длина вдоль shape
        public final double geomLen;    // полная длина по shape
        public final boolean oneway;
        public final String streetName;
        private boolean routable;       // оба конца в главной сильносвязной части
        private Edge twin;              // обратный участок двусторонней дороги

        Edge(long id, int from, int to, double lengthM, double[][] shape,
             String streetName, boolean oneway) {
            this.id = id;
            this.from = from;
            this.to = to;
            this.lengthM = lengthM;
            this.shape = shape;
            this.streetName = streetName;
            this.oneway = oneway;
            this.cum = new double[shape.length];
            for (int i = 1; i < shape.length; i++) {
                cum[i] = cum[i - 1] + RoadGraphBuilder.haversine(
                        shape[i - 1][0], shape[i - 1][1], shape[i][0], shape[i][1]);
            }
            this.geomLen = cum[shape.length - 1];
        }

        public boolean isRoutable() {
            return routable;
        }

        public Edge twin() {
            return twin;
        }
    }

    /** Готовый «снимок» графа (неизменяемый после построения). */
    public static final class Snapshot {
        private final int nodeCount;
        private final int componentSize;
        private final List<Edge> allEdges;
        private final List<Edge> routableEdges;
        private final List<List<Edge>> routableOut;
        private final Map<Long, Edge> byId;

        Snapshot(int nodeCount, int componentSize, List<Edge> allEdges,
                 List<Edge> routableEdges, List<List<Edge>> routableOut, Map<Long, Edge> byId) {
            this.nodeCount = nodeCount;
            this.componentSize = componentSize;
            this.allEdges = allEdges;
            this.routableEdges = routableEdges;
            this.routableOut = routableOut;
            this.byId = byId;
        }

        public int nodeCount() {
            return nodeCount;
        }

        /** Размер крупнейшей сильносвязной компоненты (в узлах). */
        public int componentSize() {
            return componentSize;
        }

        public List<Edge> allEdges() {
            return allEdges;
        }

        public List<Edge> routableEdges() {
            return routableEdges;
        }

        /** Исходящие маршрутные участки узла (по индексу). */
        public List<Edge> routableOut(int node) {
            return routableOut.get(node);
        }

        public Edge edgeById(long id) {
            return byId.get(id);
        }
    }

    private static final Pattern NUM = Pattern.compile("-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");
private final JdbcTemplate jdbc;
private final List<NodeRow> srcNodes;
private final List<EdgeRow> srcEdges;
private volatile Snapshot snapshot;

/** Конструктор для Spring: данные читаются из БД при первом обращении. */
@Autowired
public RoadGraph(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
    this.srcNodes = null;
    this.srcEdges = null;
}

/** Чистый конструктор без БД (для тестов на маленьких данных). */
public RoadGraph(List<NodeRow> nodes, List<EdgeRow> edges) {
    this.jdbc = null;
    this.srcNodes = List.copyOf(nodes);
    this.srcEdges = List.copyOf(edges);
    this.snapshot = build(srcNodes, srcEdges);
}

/** Текущий снимок графа (при первом вызове читает БД). */
public Snapshot snapshot() {
    Snapshot s = snapshot;
    if (s == null) {
        synchronized (this) {
            s = snapshot;
            if (s == null) {
                s = load();
                snapshot = s;
            }
        }
    }
    return s;
}

/** Перечитать данные заново. */
public synchronized void reload() {
    snapshot = load();
}

private Snapshot load() {
    if (jdbc == null) {
        return build(srcNodes, srcEdges);
    }
    List<NodeRow> nodes = jdbc.query(
            "SELECT id, lat, lon FROM road_nodes ORDER BY id",
            (rs, i) -> new NodeRow(rs.getLong("id"), rs.getDouble("lat"), rs.getDouble("lon")));
    List<EdgeRow> edges = jdbc.query(
            "SELECT id, from_node, to_node, length_m, CAST(shape AS text) AS shape_txt, "
                    + "street_name, is_oneway FROM road_edges ORDER BY id",
            (rs, i) -> new EdgeRow(rs.getLong("id"), rs.getLong("from_node"),
                    rs.getLong("to_node"), rs.getDouble("length_m"),
                    parseShape(rs.getString("shape_txt")),
                    rs.getString("street_name"), rs.getBoolean("is_oneway")));
    return build(nodes, edges);
}

/** Разбор JSON вида [[lat,lon],[lat,lon],...] без сторонних библиотек. */
static double[][] parseShape(String json) {
    if (json == null) {
        return null;
    }
    List<Double> v = new ArrayList<>();
    Matcher m = NUM.matcher(json);
    while (m.find()) {
        v.add(Double.parseDouble(m.group()));
    }
    int k = v.size() / 2;
    double[][] r = new double[k][2];
    for (int i = 0; i < k; i++) {
        r[i][0] = v.get(2 * i);
        r[i][1] = v.get(2 * i + 1);
    }
    return r;
}

private static Snapshot build(List<NodeRow> nodes, List<EdgeRow> rows) {
    // индексы узлов
    Map<Long, Integer> idx = new HashMap<>();
    for (NodeRow nr : nodes) {
        if (!idx.containsKey(nr.id())) {
            idx.put(nr.id(), idx.size());
        }
    }
    int n = idx.size();
    double[] nlat = new double[n];
    double[] nlon = new double[n];
    for (NodeRow nr : nodes) {
        int i = idx.get(nr.id());
        nlat[i] = nr.lat();
        nlon[i] = nr.lon();
    }

    // участки (с неизвестными узлами пропускаем)
    List<Edge> edges = new ArrayList<>();
    for (EdgeRow r : rows) {
        Integer f = idx.get(r.fromNode());
        Integer t = idx.get(r.toNode());
        if (f == null || t == null) {
            continue;
        }
        double[][] sh = r.shape();
        if (sh == null || sh.length < 2) {
            sh = new double[][]{{nlat[f], nlon[f]}, {nlat[t], nlon[t]}};
        }
        edges.add(new Edge(r.id(), f, t, r.lengthM(), sh, r.streetName(), r.oneway()));
    }

    // Косарайю без рекурсии
    int[][] out = csr(n, edges, false);
    int[][] in = csr(n, edges, true);
    int[] outStart = out[0];
    int[] outAdj = out[1];
    int[] inStart = in[0];
    int[] inAdj = in[1];
    boolean[] seen = new boolean[n];
    int[] order = new int[n];
    int oc = 0;
    int[] stack = new int[n];
    int[] it = new int[n];
    for (int s = 0; s < n; s++) {
        if (seen[s]) {
            continue;
        }
        int sp = 0;
        stack[sp++] = s;
        seen[s] = true;
        it[s] = outStart[s];
        while (sp > 0) {
            int v = stack[sp - 1];
            if (it[v] < outStart[v + 1]) {
                int w = outAdj[it[v]++];
                if (!seen[w]) {
                    seen[w] = true;
                    it[w] = outStart[w];
                    stack[sp++] = w;
                }
            } else {
                order[oc++] = v;
                sp--;
            }
        }
    }

    int[] comp = new int[n];
    Arrays.fill(comp, -1);
    int[] sizes = new int[n];
    int cc = 0;
    for (int k = n - 1; k >= 0; k--) {
        int s = order[k];
        if (comp[s] >= 0) {
            continue;
        }
        int sp = 0;
        stack[sp++] = s;
        comp[s] = cc;
        int size = 0;
        while (sp > 0) {
            int v = stack[--sp];
            size++;
            for (int j = inStart[v]; j < inStart[v + 1]; j++) {
                int w = inAdj[j];
                if (comp[w] < 0) {
                    comp[w] = cc;
                    stack[sp++] = w;
                }
            }
        }
        sizes[cc++] = size;
    }
    int best = -1;
    int bestSize = 0;
    for (int c = 0; c < cc; c++) {
        if (sizes[c] > bestSize) {
            bestSize = sizes[c];
            best = c;
        }
    }

    // маршрутные участки
    List<Edge> routable = new ArrayList<>();
    List<List<Edge>> rOut = new ArrayList<>();
    for (int i = 0; i < n; i++) {
        rOut.add(new ArrayList<>());
    }
    Map<Long, Edge> byId = new HashMap<>();
    for (Edge e : edges) {
        byId.put(e.id, e);
        if (best >= 0 && comp[e.from] == best && comp[e.to] == best) {
            e.routable = true;
            routable.add(e);
            rOut.get(e.from).add(e);
        }
    }

    // поиск «близнецов» двусторонних дорог (обратный участок с развёрнутым shape)
    Map<Long, List<Edge>> byDir = new HashMap<>();
    for (Edge e : routable) {
        if (!e.oneway) {
            byDir.computeIfAbsent(key(e.from, e.to), k -> new ArrayList<>()).add(e);
        }
    }
    for (Edge e : routable) {
        if (e.oneway) {
            continue;
        }
        List<Edge> cands = byDir.get(key(e.to, e.from));
        if (cands == null) {
            continue;
        }
        for (Edge c : cands) {
            if (c != e && sameReversed(e.shape, c.shape)) {
                e.twin = c;
                break;
            }
        }
    }

    return new Snapshot(n, bestSize, List.copyOf(edges), List.copyOf(routable), rOut, byId);
}

private static long key(int a, int b) {
    return ((long) a << 32) | (b & 0xffffffffL);
}

private static boolean sameReversed(double[][] a, double[][] b) {
    if (a.length != b.length) {
        return false;
    }
    for (int i = 0; i < a.length; i++) {
        double[] q = b[b.length - 1 - i];
        if (Math.abs(a[i][0] - q[0]) > 1e-9 || Math.abs(a[i][1] - q[1]) > 1e-9) {
            return false;
        }
    }
    return true;
}

/** Списки смежности в формате CSR: {start, adj}. */
private static int[][] csr(int n, List<Edge> edges, boolean reverse) {
    int[] start = new int[n + 1];
    for (Edge e : edges) {
        start[(reverse ? e.to : e.from) + 1]++;
    }
    for (int i = 0; i < n; i++) {
        start[i + 1] += start[i];
    }
    int[] pos = Arrays.copyOf(start, n);
    int[] adj = new int[edges.size()];
    for (Edge e : edges) {
        int a = reverse ? e.to : e.from;
        int b = reverse ? e.from : e.to;
        adj[pos[a]++] = b;
    }
    return new int[][]{start, adj};
}}
