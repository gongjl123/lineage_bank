package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageNeighborDO;
import com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageReadPageDO;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;

import java.util.*;

/** 请求范围内的原始图；只加载需要的节点和实际遍历的邻接关系。 */
public final class LineageReadGraph {
    private static final String TABLE = "table";
    // 影响分析和关联表接口的 items 沿用基础投影节点结构，与 graph.nodes 的展示结构不同。
    private static final Set<String> BASE_NODE_FIELDS =
            Set.of(
                    "id",
                    "type",
                    "name",
                    "qualified_name",
                    "namespace",
                    "parent_id",
                    "defined",
                    "unresolved",
                    "source_review_required",
                    "cyclic",
                    "defined_lines",
                    "referenced_lines",
                    "application",
                    "schema",
                    "value",
                    "upstream_count",
                    "downstream_count",
                    "field_count",
                    "self_reference_count",
                    "multi_node_cycle");
    private final LineageReadRepository.ReadSession session;
    private final boolean valueOnly;
    private final Map<String, Map<String, Object>> nodes = new HashMap<>();
    private final Map<String, Map<String, LineageNeighborDO>> upstream = new HashMap<>();
    private final Map<String, Map<String, LineageNeighborDO>> downstream = new HashMap<>();

    public LineageReadGraph(LineageReadRepository.ReadSession session, boolean valueOnly) {
        this.session = Objects.requireNonNull(session);
        this.valueOnly = valueOnly;
    }

    public Map<String, Object> node(String id) {
        session.revision();
        id = session.resolve(id);
        loadNodes(List.of(id));
        return new LinkedHashMap<>(nodes.get(id));
    }

    private void loadNodes(Collection<String> ids) {
        List<String> missing =
                ids.stream().filter(id -> !nodes.containsKey(id)).distinct().toList();
        for (int offset = 0; offset < missing.size(); offset += 200) {
            var batch = missing.subList(offset, Math.min(missing.size(), offset + 200));
            for (var row : session.nodes(batch)) {
                nodes.put(row.id(), row.detail());
            }
            for (String id : batch) {
                if (!nodes.containsKey(id)) {
                    throw new IllegalArgumentException("Unknown lineage node: " + id);
                }
            }
        }
    }

    private Map<String, Object> baseNode(String id) {
        var value = node(id);
        value.keySet().retainAll(BASE_NODE_FIELDS);
        return value;
    }

    private String level(String id) {
        return TABLE.equals(node(id).get("type")) ? TABLE : "column";
    }

    private void prepare(Collection<String> ids, String direction) {
        session.revision();
        Map<String, Map<String, LineageNeighborDO>> cache =
                direction.equals("upstream") ? upstream : downstream;
        var missing = ids.stream().filter(id -> !cache.containsKey(id)).distinct().toList();
        for (int offset = 0; offset < missing.size(); offset += 200) {
            var batch = missing.subList(offset, Math.min(missing.size(), offset + 200));
            String level = batch.get(0).startsWith("table:") ? TABLE : "column";
            batch.forEach(id -> cache.put(id, new TreeMap<>()));
            int page = 0;
            LineageReadPageDO<LineageNeighborDO> rows;
            do {
                rows =
                        session.neighbors(
                                new LineageNeighborQueryDO(
                                        batch,
                                        level,
                                        direction,
                                        true,
                                        true,
                                        page,
                                        500,
                                        valueOnly && level.equals("column")));
                for (var row : rows.items()) {
                    String focus = direction.equals("upstream") ? row.target() : row.source();
                    String other = direction.equals("upstream") ? row.source() : row.target();
                    cache.get(focus).put(other, row);
                }
                page += rows.items().size();
                if (rows.items().isEmpty() && page < rows.total()) {
                    throw new IllegalStateException("Incomplete adjacency page");
                }
            } while (page < rows.total());
        }
    }

    public Map<String, Collection<String>> tableSources(List<String> ids) {
        prepare(ids, "upstream");
        Map<String, Collection<String>> sources = new HashMap<>();
        for (String id : ids) {
            sources.put(id, upstream.get(id).keySet());
        }
        return sources;
    }

    private Map<String, LineageNeighborDO> neighbors(String id, String direction) {
        prepare(List.of(id), direction);
        return (direction.equals("upstream") ? upstream : downstream).get(id);
    }

    private Map<String, Object> edge(String level, String source, String target) {
        LineageNeighborDO row = downstream.getOrDefault(source, Map.of()).get(target);
        if (row == null) {
            row = upstream.getOrDefault(target, Map.of()).get(source);
        }
        if (row == null) {
            throw new IllegalStateException("Missing traversed edge");
        }
        var tuple = new StringBuilder().append("[\"");
        var encoder = new com.fasterxml.jackson.core.io.JsonStringEncoder();
        encoder.quoteAsString(source, tuple);
        tuple.append("\", \"");
        encoder.quoteAsString(target, tuple);
        var result =
                result(
                        "id",
                        LineageDigestUtils.sha256(tuple.append("\"]").toString()),
                        "source",
                        source,
                        "target",
                        target,
                        "evidence_count",
                        row.evidenceCount());
        result.putAll(session.edgeMetadata(level, source, target));
        return result;
    }

    public Map<String, Object> subgraph(
            String requestedRoot,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            LineageGraph.EdgePredicate edgeAllowed) {
        String root = session.resolve(requestedRoot);
        node(root);
        List<String> directions =
                direction.equals("both") ? List.of("upstream", "downstream") : List.of(direction);
        Set<String> chosen = new LinkedHashSet<>();
        chosen.add(root);
        Map<String, Integer> distances = new HashMap<>();
        distances.put(root, 0);
        Map<String, String> parents = new HashMap<>();
        Set<String> reasons = new TreeSet<>();
        Set<String> boundary = new TreeSet<>();
        Map<String, Traversal> traversals = new LinkedHashMap<>();
        for (String traversalDirection : directions) {
            Traversal traversal =
                    walk(root, traversalDirection, depth, maxNodes, includeConstants, edgeAllowed);
            traversals.put(traversalDirection, traversal);
            reasons.addAll(traversal.reasons());
            boundary.addAll(traversal.boundary());
            int sign = traversalDirection.equals("upstream") ? -1 : 1;
            for (Map.Entry<String, Integer> item : traversal.distance().entrySet()) {
                if (!chosen.contains(item.getKey()) && chosen.size() >= maxNodes) {
                    reasons.add("node_limit");
                    continue;
                }
                chosen.add(item.getKey());
                if (!distances.containsKey(item.getKey())) {
                    distances.put(item.getKey(), item.getValue() * sign);
                    parents.put(item.getKey(), traversal.parent().get(item.getKey()));
                }
            }
        }
        String level = level(root);
        Set<EdgePair> edgePairs = new TreeSet<>();
        List<FrontierEdge> frontierEdges = new ArrayList<>();
        for (Map.Entry<String, Traversal> entry : traversals.entrySet()) {
            boolean upstream = entry.getKey().equals("upstream");

            for (String current : new TreeSet<>(chosen)) {
                if (!entry.getValue().distance().containsKey(current)) {
                    continue;
                }
                for (String neighbor : neighbors(current, entry.getKey()).keySet()) {
                    if (level.equals(TABLE) && current.equals(neighbor)) {
                        continue;
                    }
                    if (!includeConstants && neighbor.startsWith("constant:")) {
                        continue;
                    }
                    EdgePair pair =
                            upstream
                                    ? new EdgePair(neighbor, current)
                                    : new EdgePair(current, neighbor);
                    if (edgeAllowed != null
                            && !edgeAllowed.test(pair.source(), pair.target(), entry.getKey())) {
                        continue;
                    }
                    if (entry.getValue().distance().get(current) >= depth) {
                        frontierEdges.add(new FrontierEdge(current, pair));
                    } else if (chosen.contains(neighbor)
                            && entry.getValue().distance().containsKey(neighbor)) {
                        edgePairs.add(pair);
                    }
                }
            }
        }
        for (FrontierEdge frontier : frontierEdges) {
            if (!edgePairs.contains(frontier.pair())) {
                reasons.add("depth_limit");
                boundary.add(frontier.node());
            }
        }
        int totalEdges = edgePairs.size();
        List<Map<String, Object>> edges =
                edgePairs.stream()
                        .limit(maxEdges)
                        .map(pair -> edge(level, pair.source(), pair.target()))
                        .toList();
        if (totalEdges > maxEdges) {
            reasons.add("edge_limit");
        }
        loadNodes(chosen);
        List<Map<String, Object>> resultNodes =
                new TreeSet<>(chosen)
                        .stream()
                                .map(
                                        id -> {
                                            Map<String, Object> item = node(id);
                                            item.put("distance", distances.getOrDefault(id, 0));
                                            item.put("predecessor", parents.get(id));
                                            return item;
                                        })
                                .toList();
        Map<String, Object> result =
                result(
                        "root",
                        root,
                        "direction",
                        direction,
                        "depth",
                        depth,
                        "level",
                        level,
                        "nodes",
                        resultNodes,
                        "edges",
                        edges,
                        "total_edges",
                        totalEdges,
                        "truncated",
                        !reasons.isEmpty(),
                        "reasons",
                        List.copyOf(reasons),
                        "boundary",
                        boundary.stream().filter(chosen::contains).toList());
        result.put("scope", "explicit_sources");
        result.put("edge_scope", "traversed_within_depth");
        result.put("table_self_edges_hidden", level.equals(TABLE));
        result.put("approximation", level.equals(TABLE));
        return result;
    }

    public Map<String, Object> impact(String requestedRoot, int depth, int maxNodes) {
        String root = session.resolve(requestedRoot);
        Traversal traversal = walk(root, "downstream", depth, maxNodes, false, null);
        List<String> affected =
                traversal.distance().keySet().stream()
                        .filter(id -> !id.equals(root))
                        .sorted(
                                Comparator.<String>comparingInt(traversal.distance()::get)
                                        .thenComparing(Comparator.naturalOrder()))
                        .toList();
        loadNodes(affected);
        List<String> tables =
                affected.stream()
                        .map(
                                id ->
                                        id.startsWith("table:")
                                                ? id
                                                : (String) node(id).get("parent_id"))
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList();
        List<Map<String, Object>> items =
                affected.stream()
                        .map(
                                id -> {
                                    Map<String, Object> item = baseNode(id);
                                    item.put("distance", traversal.distance().get(id));
                                    item.put("predecessor", traversal.parent().get(id));
                                    return item;
                                })
                        .toList();
        Map<String, Object> result =
                result(
                        "root",
                        root,
                        "total",
                        affected.size(),
                        "direct",
                        affected.stream().filter(id -> traversal.distance().get(id) == 1).count(),
                        "indirect",
                        affected.stream().filter(id -> traversal.distance().get(id) > 1).count(),
                        "affected_tables",
                        tables,
                        "items",
                        items,
                        "truncated",
                        !traversal.reasons().isEmpty(),
                        "reasons",
                        List.copyOf(traversal.reasons()),
                        "boundary",
                        List.copyOf(traversal.boundary()));
        result.put("approximation", level(root).equals(TABLE));
        result.put("scope", "已导入 JSON 的显式 sources；表级为保守影响范围。");
        return result;
    }

    public Map<String, Object> associatedTables(String requestedRoot, int maxNodes) {
        String root = session.resolve(requestedRoot);
        Map<String, Traversal> traversals = new LinkedHashMap<>();
        traversals.put(
                "upstream", walk(root, "upstream", Integer.MAX_VALUE, maxNodes, false, null));
        traversals.put(
                "downstream", walk(root, "downstream", Integer.MAX_VALUE, maxNodes, false, null));
        Map<String, Object> summary = new LinkedHashMap<>();
        Set<String> reasons = new TreeSet<>();
        for (Map.Entry<String, Traversal> entry : traversals.entrySet()) {
            List<Integer> distances =
                    entry.getValue().distance().entrySet().stream()
                            .filter(item -> !item.getKey().equals(root))
                            .map(Map.Entry::getValue)
                            .toList();
            summary.put(
                    entry.getKey(),
                    result(
                            "total",
                            distances.size(),
                            "direct",
                            distances.stream().filter(value -> value == 1).count(),
                            "indirect",
                            distances.stream().filter(value -> value > 1).count(),
                            "max_distance",
                            distances.stream().max(Integer::compareTo).orElse(0),
                            "truncated",
                            !entry.getValue().reasons().isEmpty()));
            reasons.addAll(entry.getValue().reasons());
        }
        Set<String> reached = new HashSet<>(traversals.get("upstream").distance().keySet());
        reached.addAll(traversals.get("downstream").distance().keySet());
        reached.remove(root);
        loadNodes(reached);
        List<Map<String, Object>> items =
                reached.stream()
                        .map(
                                id -> {
                                    Map<String, Object> item = baseNode(id);
                                    item.put(
                                            "upstream_distance",
                                            traversals.get("upstream").distance().get(id));
                                    item.put(
                                            "downstream_distance",
                                            traversals.get("downstream").distance().get(id));
                                    return item;
                                })
                        .sorted(
                                Comparator.comparingInt(this::minimumDistance)
                                        .thenComparing(item -> String.valueOf(item.get("id"))))
                        .toList();
        Map<String, Object> result =
                result(
                        "root",
                        root,
                        "total",
                        items.size(),
                        "summary",
                        summary,
                        "items",
                        items,
                        "truncated",
                        !reasons.isEmpty(),
                        "reasons",
                        List.copyOf(reasons));
        result.put("scope", "explicit_sources");
        result.put("distance_basis", "shortest_path");
        result.put("excludes_root", true);
        return result;
    }

    public Map<String, Object> tablePath(
            String requestedRoot, String requestedTarget, String direction, int maxNodes) {
        String root = session.resolve(requestedRoot);
        String target = session.resolve(requestedTarget);
        if (!level(root).equals(TABLE) || !level(target).equals(TABLE)) {
            throw new IllegalArgumentException("Table path requires table nodes");
        }
        Traversal traversal = walk(root, direction, Integer.MAX_VALUE, maxNodes, false, null);
        if (target.equals(root) || !traversal.parent().containsKey(target)) {
            throw new IllegalArgumentException(
                    traversal.reasons().isEmpty() ? "所选方向没有找到关联路径；请刷新关联表清单。" : "查询已达节点上限，暂未找到该路径。");
        }
        List<String> path = new ArrayList<>();
        path.add(target);
        while (!path.get(path.size() - 1).equals(root)) {
            path.add(traversal.parent().get(path.get(path.size() - 1)));
        }
        if (direction.equals("downstream")) {
            Collections.reverse(path);
        }
        if (path.size() > 300) {
            throw new IllegalArgumentException("路径超过 300 个节点，请在关联清单中分段查看。");
        }
        loadNodes(path);
        int sign = direction.equals("upstream") ? -1 : 1;
        List<Map<String, Object>> resultNodes =
                path.stream()
                        .map(
                                id -> {
                                    Map<String, Object> item = node(id);
                                    item.put("distance", sign * traversal.distance().get(id));
                                    return item;
                                })
                        .toList();
        List<Map<String, Object>> edges = new ArrayList<>();
        for (int index = 0; index < path.size() - 1; index++) {
            edges.add(edge(TABLE, path.get(index), path.get(index + 1)));
        }
        Map<String, Object> result =
                result(
                        "root",
                        root,
                        "target",
                        target,
                        "direction",
                        direction,
                        "level",
                        TABLE,
                        "depth",
                        traversal.distance().get(target),
                        "path",
                        path,
                        "path_mode",
                        true,
                        "nodes",
                        resultNodes,
                        "edges",
                        edges,
                        "total_edges",
                        edges.size(),
                        "truncated",
                        false,
                        "reasons",
                        List.of());
        result.put("approximation", true);
        result.put("scope", "explicit_sources");
        result.put("path_kind", "one_shortest_path");
        return result;
    }

    private Traversal walk(
            String root,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            LineageGraph.EdgePredicate edgeAllowed) {
        node(root);
        Map<String, Integer> distance = new LinkedHashMap<>();
        Map<String, String> parent = new HashMap<>();
        Set<String> reasons = new TreeSet<>();
        Set<String> boundary = new TreeSet<>();
        Deque<String> queue = new ArrayDeque<>();
        distance.put(root, 0);
        queue.add(root);
        while (!queue.isEmpty()) {
            // 广度优先遍历每一层时批量预取，避免对每条连线单独执行 SQL。
            prepare(List.copyOf(queue), direction);
            int width = queue.size();
            for (int at = 0; at < width; at++) {
                String current = queue.removeFirst();
                for (String neighbor : new TreeSet<>(neighbors(current, direction).keySet())) {
                    String source = direction.equals("upstream") ? neighbor : current;
                    String target = direction.equals("upstream") ? current : neighbor;
                    if (edgeAllowed != null && !edgeAllowed.test(source, target, direction)) {
                        continue;
                    }
                    if (!includeConstants && neighbor.startsWith("constant:")) {
                        continue;
                    }
                    if (distance.containsKey(neighbor)) {
                        continue;
                    }
                    if (distance.get(current) >= depth) {
                        reasons.add("depth_limit");
                        boundary.add(current);
                        continue;
                    }
                    if (distance.size() >= maxNodes) {
                        reasons.add("node_limit");
                        boundary.add(current);
                        continue;
                    }
                    distance.put(neighbor, distance.get(current) + 1);
                    parent.put(neighbor, current);
                    queue.addLast(neighbor);
                }
            }
        }
        return new Traversal(distance, parent, reasons, boundary);
    }

    private int minimumDistance(Map<String, Object> item) {
        return Arrays.asList(item.get("upstream_distance"), item.get("downstream_distance"))
                .stream()
                .filter(Objects::nonNull)
                .mapToInt(value -> (Integer) value)
                .min()
                .orElse(Integer.MAX_VALUE);
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private record Traversal(
            Map<String, Integer> distance,
            Map<String, String> parent,
            Set<String> reasons,
            Set<String> boundary) {}

    private record EdgePair(String source, String target) implements Comparable<EdgePair> {
        @Override
        public int compareTo(EdgePair other) {
            int sourceOrder = source.compareTo(other.source);
            return sourceOrder == 0 ? target.compareTo(other.target) : sourceOrder;
        }
    }

    private record FrontierEdge(String node, EdgePair pair) {}
}
