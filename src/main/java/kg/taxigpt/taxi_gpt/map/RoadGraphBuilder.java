package kg.taxigpt.taxi_gpt.map;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Чистая логика построения графа дорог из Overpass JSON. Без базы данных.
 */
public class RoadGraphBuilder {

    private static final double EARTH_RADIUS_M = 6371000.0;

    /** Узел графа (перекрёсток или конец дороги). */
    public record GraphNode(long id, double lat, double lon) {
    }

    /** Участок дороги. shape: список пар [lat, lon] от from к to. */
    public record GraphEdge(long fromNode, long toNode, double lengthM,
                            List<double[]> shape, String streetName, boolean oneway) {
    }

    /** Результат построения (уже без островов). */
    public record Result(int waysRead,
                         List<GraphNode> nodes,
                         List<GraphEdge> edges,
                         int nodesRemovedAsIslands,
                         int edgesSkipped,
                         int weakComponentSize,
                         int strongComponentSize) {
    }

    private enum Direction { BOTH, FORWARD, REVERSE }

    private record Way(long[] nodeIds, double[][] pts, String name, Direction dir) {
    }

    /** Расстояние по формуле гаверсинуса, метры. */
    public static double haversine(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    public Result build(JsonNode root) {
        // 1. читаем дороги
        int waysRead = 0;
        List<Way> ways = new ArrayList<>();
        for (JsonNode el : root.path("elements")) {
            if (!"way".equals(el.path("type").asText())) {
                continue;
            }
            waysRead++;
            JsonNode nodesJ = el.path("nodes");
            JsonNode geomJ = el.path("geometry");
            int n = nodesJ.size();
            if (n < 2 || geomJ.size() != n) {
                continue; // битая дорога
            }
            long[] ids = new long[n];
            double[][] pts = new double[n][];
            for (int i = 0; i < n; i++) {
                ids[i] = nodesJ.get(i).asLong();
                pts[i] = new double[]{geomJ.get(i).path("lat").asDouble(),
                        geomJ.get(i).path("lon").asDouble()};
            }
            JsonNode tags = el.path("tags");
            String name = tags.hasNonNull("name") ? tags.get("name").asText().trim() : null;
            if (name != null && name.isEmpty()) {
                name = null;
            }
            ways.add(new Way(ids, pts, name, direction(tags)));
        }

        // 2. узлы: концы дорог + точки, общие для 2+ разных дорог (только по номерам OSM)
        Map<Long, Integer> wayCount = new HashMap<>();
        Map<Long, double[]> coords = new HashMap<>();
        TreeSet<Long> nodeSet = new TreeSet<>();
        for (Way w : ways) {
            Set<Long> seenInWay = new HashSet<>();
            for (int i = 0; i < w.nodeIds().length; i++) {
                long id = w.nodeIds()[i];
                coords.putIfAbsent(id, w.pts()[i]);
                if (seenInWay.add(id)) {
                    wayCount.merge(id, 1, Integer::sum);
                }
            }
            nodeSet.add(w.nodeIds()[0]);
            nodeSet.add(w.nodeIds()[w.nodeIds().length - 1]);
        }
        for (Map.Entry<Long, Integer> e : wayCount.entrySet()) {
            if (e.getValue() >= 2) {
                nodeSet.add(e.getKey());
            }
        }
        // 3. режем дороги на участки
        List<GraphEdge> edges = new ArrayList<>();
        int skipped = 0;
        for (Way w : ways) {
            long[] ids = w.nodeIds();
            double[][] pts = w.pts();
            int start = 0;
            for (int i = 1; i < ids.length; i++) {
                if (!nodeSet.contains(ids[i])) {
                    continue;
                }
                long a = ids[start];
                long b = ids[i];
                List<double[]> shape = new ArrayList<>();
                double len = 0;
                for (int k = start; k <= i; k++) {
                    shape.add(pts[k]);
                    if (k > start) {
                        len += haversine(pts[k - 1][0], pts[k - 1][1], pts[k][0], pts[k][1]);
                    }
                }
                start = i;
                if (a == b || len <= 0) {
                    skipped++; // петля или нулевая длина
                    continue;
                }
                switch (w.dir()) {
                    case FORWARD -> edges.add(new GraphEdge(a, b, len, shape, w.name(), true));
                    case REVERSE -> edges.add(new GraphEdge(b, a, len, reversed(shape), w.name(), true));
                    default -> {
                        edges.add(new GraphEdge(a, b, len, shape, w.name(), false));
                        edges.add(new GraphEdge(b, a, len, reversed(shape), w.name(), false));
                    }
                }
            }
        }

        // 4. крупнейшая слабосвязная часть (union-find)
        List<Long> ids = new ArrayList<>(nodeSet);
        int n = ids.size();
        Map<Long, Integer> idx = new HashMap<>();
        for (int i = 0; i < n; i++) {
            idx.put(ids.get(i), i);
        }
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        for (GraphEdge e : edges) {
            int ra = find(parent, idx.get(e.fromNode()));
            int rb = find(parent, idx.get(e.toNode()));
            if (ra != rb) {
                parent[ra] = rb;
            }
        }
        int[] size = new int[n];
        for (int i = 0; i < n; i++) {
            size[find(parent, i)]++;
        }
        int bestRoot = -1;
        int bestSize = 0;
        for (int i = 0; i < n; i++) {
            int r = find(parent, i);
            if (size[r] > bestSize) { // при равенстве побеждает компонента с меньшим id узла
                bestSize = size[r];
                bestRoot = r;
            }
        }

        List<GraphNode> mainNodes = new ArrayList<>();
        Map<Long, Integer> local = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (find(parent, i) == bestRoot) {
                long id = ids.get(i);
                double[] c = coords.get(id);
                local.put(id, mainNodes.size());
                mainNodes.add(new GraphNode(id, c[0], c[1]));
            }
        }
        List<GraphEdge> mainEdges = new ArrayList<>();
        List<int[]> arcs = new ArrayList<>();
        for (GraphEdge e : edges) {
            if (local.containsKey(e.fromNode()) && local.containsKey(e.toNode())) {
                mainEdges.add(e);
                arcs.add(new int[]{local.get(e.fromNode()), local.get(e.toNode())});
            }
        }
        int strong = largestStrongComponent(mainNodes.size(), arcs);

        return new Result(waysRead, mainNodes, mainEdges, n - mainNodes.size(),
                skipped, mainNodes.size(), strong);
    }

    // направление дороги по тегам oneway / junction
    private static Direction direction(JsonNode tags) {
        String ow = tags.hasNonNull("oneway")
                ? tags.get("oneway").asText().trim().toLowerCase(Locale.ROOT) : "";
        if (!ow.isEmpty()) {
            return switch (ow) {
                case "yes", "true", "1" -> Direction.FORWARD;
                case "-1", "reverse" -> Direction.REVERSE;
                default -> Direction.BOTH; // no и всё прочее
            };
        }
        String junction = tags.hasNonNull("junction") ? tags.get("junction").asText() : "";
        return "roundabout".equals(junction) ? Direction.FORWARD : Direction.BOTH;
    }

    private static List<double[]> reversed(List<double[]> shape) {
        List<double[]> r = new ArrayList<>(shape);
        Collections.reverse(r);
        return r;
    }

    private static int find(int[] p, int x) {
        while (p[x] != x) {
            p[x] = p[p[x]];
            x = p[x];
        }
        return x;
    }

    // размер крупнейшей сильносвязной компоненты (Косарайю, без рекурсии)
    private static int largestStrongComponent(int n, List<int[]> arcs) {
        List<List<Integer>> g = new ArrayList<>();
        List<List<Integer>> r = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            g.add(new ArrayList<>());
            r.add(new ArrayList<>());
        }
        for (int[] a : arcs) {
            g.get(a[0]).add(a[1]);
            r.get(a[1]).add(a[0]);
        }
        boolean[] seen = new boolean[n];
        int[] order = new int[n];
        int oc = 0;
        for (int s = 0; s < n; s++) {
            if (seen[s]) {
                continue;
            }
            Deque<int[]> st = new ArrayDeque<>();
            st.push(new int[]{s, 0});
            seen[s] = true;
            while (!st.isEmpty()) {
                int[] top = st.peek();
                List<Integer> adj = g.get(top[0]);
                if (top[1] < adj.size()) {
                    int nx = adj.get(top[1]++);
                    if (!seen[nx]) {
                        seen[nx] = true;
                        st.push(new int[]{nx, 0});
                    }
                } else {
                    order[oc++] = top[0];
                    st.pop();
                }
            }
        }
        Arrays.fill(seen, false);
        int best = 0;
        for (int k = oc - 1; k >= 0; k--) {
            int s = order[k];
            if (seen[s]) {
                continue;
            }
            int cnt = 0;
            Deque<Integer> st = new ArrayDeque<>();
            st.push(s);
            seen[s] = true;
            while (!st.isEmpty()) {
                int v = st.pop();
                cnt++;
                for (int nx : r.get(v)) {
                    if (!seen[nx]) {
                        seen[nx] = true;
                        st.push(nx);
                    }
                }
            }
            best = Math.max(best, cnt);
        }
        return best;
    }
}

