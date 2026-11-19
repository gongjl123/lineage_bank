package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordScopeDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordSearchDO;

import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.enums.SourceKind;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.function.Predicate;

/**
 * 由当前已导入文档构建的不可变血缘图快照。
 * 连线始终从来源指向目标；上游、下游遍历均基于这一方向约定。
 */
public final class LineageGraph {

    @FunctionalInterface
    public interface EdgePredicate {
        boolean test(String source, String target, String traversal);
    }

    @FunctionalInterface
    interface ColumnProjector {
        ColumnProjection project(String qualifiedName);
    }

    record ColumnProjection(String qualifiedName, String parentTable)
            implements java.io.Serializable {
        static ColumnProjection identity(String qualifiedName) {
            int separator = qualifiedName.lastIndexOf("::");
            return new ColumnProjection(qualifiedName, qualifiedName.substring(0, separator));
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final com.fasterxml.jackson.databind.ObjectWriter QUERY_JSON =
            JSON.writer()
                    .with(
                            com.fasterxml.jackson.databind.SerializationFeature
                                    .ORDER_MAP_ENTRIES_BY_KEYS);
    private static final String TABLE = "table";
    private static final String COLUMN = "column";
    private static final String CONSTANT = "constant";

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<String, List<String>> tableIdsByName = new HashMap<>();
    private final List<Node> searchOrder;
    private final List<Node> emptyQueryOrder;
    private final List<Map<String, Object>> relations = new java.util.ArrayList<>();
    private final List<Map<String, Object>> derivations = new java.util.ArrayList<>();
    private final List<LineageIssue> issues = new java.util.ArrayList<>();
    private final Map<String, Map<String, List<Integer>>> tableOutgoing = new HashMap<>();
    private final Map<String, Map<String, List<Integer>>> tableIncoming = new HashMap<>();
    private final Map<String, Map<String, List<Integer>>> columnOutgoing = new HashMap<>();
    private final Map<String, Map<String, List<Integer>>> columnIncoming = new HashMap<>();
    private final Map<String, List<Integer>> byTarget = new HashMap<>();
    private final Map<String, List<String>> children = new HashMap<>();
    private final Map<String, List<List<String>>> cycles = new LinkedHashMap<>();
    private final Map<String, Set<String>> multiNodeCycleMembers = new HashMap<>();
    private final List<ValueLineageDecision> relationDecisions = new java.util.ArrayList<>();
    private final ValueLineageDecider valueLineageDecider;
    private final int documentCount;
    private final BusinessIndex business;
    private final List<LineageDocumentDO> sourceDocuments;
    private final List<LineageIssue> initialIssues;
    private final ColumnProjector columnProjector;
    private final boolean projected;
    private final LineageGraph original;
    private final boolean sameOriginalDocuments;
    private final Map<String, Integer> originalMemberCounts = new HashMap<>();
    private final Map<String, String> originalIds = new HashMap<>();
    private final Map<String, Object> snapshotStats;

    public LineageGraph(List<LineageDocumentDO> documents, List<LineageIssue> initialIssues) {
        this(documents, initialIssues, relation -> true);
    }

    public LineageGraph(
            List<LineageDocumentDO> documents,
            List<LineageIssue> initialIssues,
            ValueLineageDecider valueLineageDecider) {
        this(documents, initialIssues, valueLineageDecider, ColumnProjection::identity, null);
    }

    LineageGraph(
            List<LineageDocumentDO> documents,
            List<LineageIssue> initialIssues,
            ValueLineageDecider valueLineageDecider,
            ColumnProjector columnProjector,
            LineageGraph original) {
        this.documentCount = documents.size();
        this.sourceDocuments = java.util.List.copyOf(documents);
        this.initialIssues = java.util.List.copyOf(initialIssues);
        this.valueLineageDecider =
                Objects.requireNonNull(valueLineageDecider, "valueLineageDecider");
        this.columnProjector = Objects.requireNonNull(columnProjector, "columnProjector");
        this.original = original;
        this.sameOriginalDocuments = original != null && documents == original.sourceDocuments;
        this.projected = original != null;
        initialIssues.stream()
                .filter(
                        item ->
                                !item.code().equals("EMPTY_SOURCES")
                                        && !item.code().equals("EMPTY_SOURCES_USED"))
                .forEach(issues::add);
        Map<String, Set<String>> targetDocuments = new HashMap<>();
        for (LineageDocumentDO document : documents) {
            addDocument(document, targetDocuments);
        }
        finalizeSnapshot(targetDocuments);
        // 稳定排序只保存快照自身的节点引用，不缓存请求查询结果。
        this.searchOrder =
                nodes.values().stream()
                        .sorted(Comparator.comparing((Node node) -> node.qualifiedName))
                        .toList();
        for (Node node : searchOrder) {
            if (TABLE.equals(node.type)) {
                tableIdsByName.computeIfAbsent(node.name, key -> new ArrayList<>()).add(node.id);
            }
        }
        this.emptyQueryOrder =
                searchOrder.stream()
                        .sorted(Comparator.comparing((Node node) -> !node.name.isEmpty()))
                        .toList();
        if (original != null) {
            original.nodeIds().stream()
                    .filter(id -> id.startsWith("column:"))
                    .forEach(
                            id -> {
                                String projectedId = projectNodeId(id);
                                originalMemberCounts.merge(projectedId, 1, Integer::sum);
                                originalIds.put(projectedId, id);
                            });
        }
        this.business = new BusinessIndex(this);
        this.snapshotStats = buildStats();
    }

    public String resolve(String nodeId) {
        if (!nodes.containsKey(nodeId)) {
            throw new IllegalArgumentException("Unknown lineage node: " + nodeId);
        }
        return nodeId;
    }

    /** 基于表索引精确匹配资产；各个可选筛选条件独立生效。 */
    public List<String> findTableIds(String tableName, String application, String schema) {
        String name =
                com.icbc.val.domain.model.lineage.catalog.QualifiedReference.identifier(tableName);
        String app = application == null ? "" : application.strip();
        String namespace =
                schema == null || schema.isBlank()
                        ? ""
                        : com.icbc.val.domain.model.lineage.catalog.QualifiedReference.identifier(
                                schema);
        return tableIdsByName.getOrDefault(name, List.of()).stream()
                .filter(
                        id -> {
                            String reference = nodes.get(id).qualifiedName;
                            return (app.isEmpty()
                                            || ScopedReference.application(reference)
                                                    .equalsIgnoreCase(app))
                                    && (namespace.isEmpty()
                                            || com.icbc.val.domain.model.lineage.catalog
                                                    .QualifiedReference.parse(
                                                            ScopedReference.plain(reference))
                                                    .schema()
                                                    .equals(namespace));
                        })
                .toList();
    }

    public List<String> fieldIds(String tableId) {
        if (!TABLE.equals(requiredNode(tableId).type)) {
            throw new IllegalArgumentException("需要指定数据表");
        }
        return List.copyOf(children.getOrDefault(tableId, List.of()));
    }

    /** 仅统计直接邻接且排除自身引用；摘要总数不受图遍历预算影响。 */
    public List<String> directNodeIds(String nodeId, String direction) {
        requiredNode(nodeId);
        if (!Set.of("upstream", "downstream").contains(direction)) {
            throw new IllegalArgumentException("无效的血缘方向");
        }
        return (direction.equals("upstream") ? incoming(level(nodeId)) : outgoing(level(nodeId)))
                .getOrDefault(nodeId, Map.of()).keySet().stream()
                        .filter(id -> !id.equals(nodeId))
                        .sorted()
                        .toList();
    }

    public Map<String, Object> node(String nodeId) {
        Node node = requiredNode(nodeId);
        String level = level(nodeId);
        Map<String, Map<String, List<Integer>>> incoming = incoming(level);
        Map<String, Map<String, List<Integer>>> outgoing = outgoing(level);
        Map<String, List<Integer>> upstream = incoming.getOrDefault(nodeId, Map.of());
        Map<String, List<Integer>> downstream = outgoing.getOrDefault(nodeId, Map.of());
        Map<String, Object> result = node.toMap();
        result.put("upstream_count", upstream.size() - (upstream.containsKey(nodeId) ? 1 : 0));
        result.put(
                "downstream_count", downstream.size() - (downstream.containsKey(nodeId) ? 1 : 0));
        result.put("field_count", children.getOrDefault(nodeId, List.of()).size());
        result.put("self_reference_count", downstream.getOrDefault(nodeId, List.of()).size());
        result.put(
                "multi_node_cycle",
                multiNodeCycleMembers.getOrDefault(level, Set.of()).contains(nodeId));
        return result;
    }

    public Map<String, Object> stats() {
        // 图本身不可变，返回独立 Map 即可，无需再次扫描整个图工作区。
        Map<String, Object> result = new LinkedHashMap<>(snapshotStats);
        result.put(
                "issue_counts", new LinkedHashMap<>((Map<?, ?>) snapshotStats.get("issue_counts")));
        result.put("cycles", new LinkedHashMap<>((Map<?, ?>) snapshotStats.get("cycles")));
        Map<String, Object> analysis = new LinkedHashMap<>();
        ((Map<?, ?>) snapshotStats.get("sql_analysis"))
                .forEach((key, value) -> analysis.put((String) key, value));
        analysis.put("statuses", new LinkedHashMap<>((Map<?, ?>) analysis.get("statuses")));
        result.put("sql_analysis", analysis);
        return result;
    }

    private Map<String, Object> buildStats() {
        Map<String, Long> types = new HashMap<>();
        Set<String> namespaces = new java.util.LinkedHashSet<>();
        long externalColumns = 0;
        long externalTables = 0;
        for (Node node : nodes.values()) {
            types.merge(node.type, 1L, Long::sum);
            if (COLUMN.equals(node.type) && !node.defined) {
                externalColumns++;
            }
            if (TABLE.equals(node.type) && !node.defined) {
                externalTables++;
            }
            if (!CONSTANT.equals(node.type)) {
                namespaces.add(ScopedReference.plain(node.namespace));
            }
        }
        Map<String, Long> issueCounts =
                issues.stream()
                        .collect(
                                Collectors.groupingBy(
                                        LineageIssue::code,
                                        LinkedHashMap::new,
                                        Collectors.counting()));
        Map<String, Integer> cycleCounts = new LinkedHashMap<>();
        cycles.forEach((key, value) -> cycleCounts.put(key, value.size()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documents", documentCount);
        result.put("entities", nodes.size());
        result.put("tables", types.getOrDefault(TABLE, 0L));
        result.put("columns", types.getOrDefault(COLUMN, 0L));
        result.put("constants", types.getOrDefault(CONSTANT, 0L));
        result.put("relations", relations.size());
        result.put("derivations", derivations.size());
        result.put("table_edges", edgeCount(tableOutgoing));
        result.put("column_edges", edgeCount(columnOutgoing));
        result.put("external_columns", externalColumns);
        result.put("external_tables", externalTables);
        result.put("issues", issues.size());
        result.put("issue_counts", issueCounts);
        Map<String, Long> sqlStatuses =
                relations.stream()
                        .map(item -> (Map<?, ?>) item.get("sql_analysis"))
                        .collect(
                                Collectors.groupingBy(
                                        item -> String.valueOf(item.get("status")),
                                        LinkedHashMap::new,
                                        Collectors.counting()));
        result.put(
                "sql_analysis",
                result(
                        "relations",
                        relations.size(),
                        "statuses",
                        sqlStatuses,
                        "requires_review",
                        sqlStatuses.getOrDefault("fallback", 0L)));
        result.put("cycles", cycleCounts);
        result.put(
                "namespaces",
                java.util.List.copyOf(
                        namespaces.stream().sorted(Comparator.naturalOrder()).toList()));
        return result;
    }

    public Map<String, Object> search(
            LineageNodeFilterDO filter,
            int offset,
            int limit,
            String line,
            Set<String> visibleNodes) {
        return search(
                filter,
                offset,
                limit,
                line,
                visibleNodes,
                null);
    }

    /** 先按当前视图执行文本筛选再分页，避免为全部节点构建详情。 */
    public Map<String, Object> search(
            LineageNodeFilterDO filter,
            int offset,
            int limit,
            String line,
            Set<String> visibleNodes,
            Predicate<String> viewMatch) {
        String needle = valueOrEmpty(filter.query()).toUpperCase(Locale.ROOT);
        boolean global = filter.parentId() == null || filter.parentId().isBlank();
        Collection<Node> candidates;
        if (global) {
            if (viewMatch == null && needle.isEmpty()) {
                candidates = emptyQueryOrder;
            } else {
                candidates = searchOrder;
            }
        } else {
            candidates =
                    children.getOrDefault(filter.parentId(), List.of()).stream()
                            .map(nodes::get)
                            .toList();
        }
        Stream<Node> matched =
                candidates.stream()
                        .filter(Objects::nonNull)
                        .filter(n -> visibleNodes == null || visibleNodes.contains(n.id))
                        .filter(
                                n ->
                                        filter.kind() == null
                                                || filter.kind().equals("all")
                                                || n.type.equals(filter.kind()))
                        .filter(
                                n ->
                                        needle.isEmpty()
                                                || n.id.contains(needle)
                                                || n.qualifiedName.contains(needle))
                        .filter(
                                n ->
                                        filter.namespace() == null
                                                || filter.namespace().isBlank()
                                                || ScopedReference.plain(n.namespace)
                                                        .equals(filter.namespace()))
                        .filter(
                                n ->
                                        filter.status() == null
                                                || filter.status().equals("all")
                                                || filter.status().equals("defined") == n.defined)
                        .filter(
                                n ->
                                        line == null
                                                || line.isBlank()
                                                || n.definedLines.contains(line))
                        .filter(n -> viewMatch == null || viewMatch.test(n.id));
        if (!global || (viewMatch == null && !needle.isEmpty())) {
            matched =
                    matched.sorted(
                            Comparator.comparing(
                                            (Node n) -> viewMatch == null && !n.name.equals(needle))
                                    .thenComparing(n -> n.qualifiedName));
        }
        int start = Math.max(0, offset);
        int pageSize = Math.max(0, limit);
        int total = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        var iterator = matched.iterator();
        while (iterator.hasNext()) {
            Node node = iterator.next();
            if (total++ >= start && items.size() < pageSize) {
                items.add(node(node.id));
            }
        }
        return result("total", total, "offset", offset, "items", List.copyOf(items));
    }

    public boolean valueEdge(String source, String target) {
        for (int index :
                columnOutgoing.getOrDefault(source, Map.of()).getOrDefault(target, List.of())) {
            if (relationDecisions.get(index).suppliesTargetValue()) {
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> subgraph(
            String root,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            EdgePredicate edgeAllowed) {
        requiredNode(root);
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
            Map<String, Map<String, List<Integer>>> adjacency =
                    upstream ? incoming(level) : outgoing(level);
            for (String current : new TreeSet<>(chosen)) {
                if (!entry.getValue().distance().containsKey(current)) {
                    continue;
                }
                for (String neighbor : adjacency.getOrDefault(current, Map.of()).keySet()) {
                    if (level.equals(TABLE) && current.equals(neighbor)) {
                        continue;
                    }
                    if (!includeConstants && requiredNode(neighbor).type.equals(CONSTANT)) {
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

    public Map<String, Object> impact(String root, int depth, int maxNodes) {
        Traversal traversal = walk(root, "downstream", depth, maxNodes, false, null);
        List<String> affected =
                traversal.distance().keySet().stream()
                        .filter(id -> !id.equals(root))
                        .sorted(
                                Comparator.<String>comparingInt(traversal.distance()::get)
                                        .thenComparing(Comparator.naturalOrder()))
                        .toList();
        List<String> tables =
                affected.stream()
                        .map(
                                id ->
                                        requiredNode(id).type.equals(TABLE)
                                                ? id
                                                : requiredNode(id).parentId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList();
        List<Map<String, Object>> items =
                affected.stream()
                        .map(
                                id -> {
                                    Map<String, Object> item = node(id);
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

    public Map<String, Object> associatedTables(String root, int maxNodes) {
        Map<String, Traversal> traversals = new LinkedHashMap<>();
        traversals.put("upstream", walk(root, "upstream", nodes.size(), maxNodes, false, null));
        traversals.put("downstream", walk(root, "downstream", nodes.size(), maxNodes, false, null));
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
        List<Map<String, Object>> items =
                reached.stream()
                        .map(
                                id -> {
                                    Map<String, Object> item = node(id);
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
            String root, String target, String direction, int maxNodes) {
        if (!level(root).equals(TABLE) || !level(target).equals(TABLE)) {
            throw new IllegalArgumentException("Table path requires table nodes");
        }
        Traversal traversal = walk(root, direction, nodes.size(), maxNodes, false, null);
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

    public Map<String, Object> evidence(
            String root, String source, String target, int offset, int limit, String query) {
        return evidence(root, source, target, offset, limit, query, null);
    }

    public Map<String, Object> evidence(
            String root,
            String source,
            String target,
            int offset,
            int limit,
            String query,
            Set<Integer> allowedRelations) {
        String level = level(root);
        Set<Integer> indices = new TreeSet<>();
        if (source != null && !source.isBlank() && target != null && !target.isBlank()) {
            indices.addAll(
                    outgoing(level).getOrDefault(source, Map.of()).getOrDefault(target, List.of()));
        } else {
            incoming(level).getOrDefault(root, Map.of()).values().forEach(indices::addAll);
            outgoing(level).getOrDefault(root, Map.of()).values().forEach(indices::addAll);
        }
        if (allowedRelations != null) {
            indices.retainAll(allowedRelations);
        }
        int unfilteredTotal = indices.size();
        String needle = valueOrEmpty(query).trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> matched =
                indices.stream()
                        .map(index -> evidenceItem(index))
                        .filter(item -> needle.isEmpty() || matchesText(item, needle))
                        .toList();
        long upstream = 0;
        long downstream = 0;
        long internal = 0;
        for (Map<String, Object> item : matched) {
            String relationSource = String.valueOf(item.get("source"));
            String relationTarget = String.valueOf(item.get("target"));
            if (level.equals(TABLE)) {
                relationSource = requiredNode(relationSource).parentId;
                relationTarget = requiredNode(relationTarget).parentId;
            }
            if (root.equals(relationSource) && root.equals(relationTarget)) {
                internal++;
            } else if (root.equals(relationTarget)) {
                upstream++;
            } else if (root.equals(relationSource)) {
                downstream++;
            }
        }
        List<Map<String, Object>> items =
                matched.stream().skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList();
        Map<String, Object> result =
                result(
                        "total",
                        matched.size(),
                        "unfiltered_total",
                        unfilteredTotal,
                        "direct_upstream",
                        upstream,
                        "direct_downstream",
                        downstream,
                        "internal",
                        internal,
                        "scope",
                        "direct_relations",
                        "query",
                        valueOrEmpty(query).trim(),
                        "offset",
                        offset,
                        "items",
                        items);
        return result;
    }

    public Map<String, Object> definitions(String root, int offset, int limit, String query) {
        List<String> targets =
                level(root).equals(TABLE) ? children.getOrDefault(root, List.of()) : List.of(root);
        List<Integer> indices =
                targets.stream()
                        .flatMap(target -> byTarget.getOrDefault(target, List.of()).stream())
                        .sorted()
                        .toList();
        int unfilteredTotal = indices.size();
        String needle = valueOrEmpty(query).trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> matched =
                indices.stream()
                        .<Map<String, Object>>map(
                                index -> new LinkedHashMap<>(derivations.get(index)))
                        .filter(item -> needle.isEmpty() || matchesText(item, needle))
                        .toList();
        List<Map<String, Object>> items =
                matched.stream().skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList();
        return result(
                "total",
                matched.size(),
                "unfiltered_total",
                unfilteredTotal,
                "query",
                valueOrEmpty(query).trim(),
                "offset",
                offset,
                "items",
                items);
    }

    public List<LineageIssue> issues() {
        return java.util.List.copyOf(issues);
    }

    public List<Map<String, Object>> entityRecords() {
        return nodes.values().stream().map(Node::toMap).toList();
    }

    public List<Map<String, Object>> derivationRecords() {
        return derivations.stream()
                .map(item -> Collections.unmodifiableMap(new LinkedHashMap<>(item)))
                .toList();
    }

    public List<Map<String, Object>> relationRecordsForStorage() {
        return relations.stream()
                .map(item -> Collections.unmodifiableMap(new LinkedHashMap<>(item)))
                .toList();
    }

    /** 按需生成存储行，并先输出父节点再输出字段，满足即时外键检查。 */
    public Stream<Map<String, Object>> streamEntityRecordsForStorage() {
        return Stream.concat(
                        nodes.values().stream().filter(node -> !COLUMN.equals(node.type)),
                        nodes.values().stream().filter(node -> COLUMN.equals(node.type)))
                .map(Node::toMap);
    }

    public Stream<Map<String, Object>> streamDerivationRecordsForStorage() {
        return derivations.stream().map(Collections::unmodifiableMap);
    }

    public Stream<Map<String, Object>> streamRelationRecordsForStorage() {
        return relations.stream().map(Collections::unmodifiableMap);
    }

    /** 发布记录保留原始遍历顺序，以及补充展示信息之前的文本搜索语义。 */
    Stream<LineageQueryRecordDO> streamQueryRecords(String view, List<LineageIssue> issueSource) {
        var evidence =
                java.util.stream.IntStream.range(0, relations.size())
                        .mapToObj(
                                index -> {
                                    Map<String, Object> item = evidenceItem(index);
                                    String source = String.valueOf(item.get("source"));
String target = String.valueOf(item.get("target"));

                                    return queryRecord(
                                            view,
                                            LineageRecordQueryDO.Kind.EVIDENCE,
                                            index,
                                            new LineageQueryRecordScopeDO(
                                                    source,
                                                    target,
                                                    requiredNode(source).parentId,
                                                    requiredNode(target).parentId),
                                            new LineageQueryRecordSearchDO(
                                                    "", "", querySearchText(item)),
                                            item);
                                });
        var definitions =
                java.util.stream.IntStream.range(0, derivations.size())
                        .mapToObj(
                                index -> {
                                    Map<String, Object> item = derivations.get(index);
                                    String target = String.valueOf(item.get("target"));
                                    return queryRecord(
                                            view,
                                            LineageRecordQueryDO.Kind.DEFINITION,
                                            index,
                                            new LineageQueryRecordScopeDO(
                                                    null,
                                                    target,
                                                    null,
                                                    requiredNode(target).parentId),
                                            new LineageQueryRecordSearchDO(
                                                    "", "", querySearchText(item)),
                                            item);
                                });
        var issueRows =
                java.util.stream.IntStream.range(0, issueSource.size())
                        .mapToObj(
                                index -> {
                                    LineageIssue issue = issueSource.get(index);
                                    Map<String, Object> item = issue.displayRecord();
                                    return queryRecord(
                                            view,
                                            LineageRecordQueryDO.Kind.ISSUE,
                                            index,
                                            new LineageQueryRecordScopeDO(null, null, null, null),
                                            new LineageQueryRecordSearchDO(
                                                    issue.code(),
                                                    issue.severity().name(),
                                                    item.toString().toUpperCase(Locale.ROOT)),
                                            item);
                                });
        var aggregates =
                Stream.of(
                        queryRecord(
                                view,
                                LineageRecordQueryDO.Kind.STATS,
                                0,
                                new LineageQueryRecordScopeDO(null, null, null, null),
                                new LineageQueryRecordSearchDO("", "", ""),
                                stats()),
                        queryRecord(
                                view,
                                LineageRecordQueryDO.Kind.LINES,
                                0,
                                new LineageQueryRecordScopeDO(null, null, null, null),
                                new LineageQueryRecordSearchDO("", "", ""),
                                queryLines(view)));
        return Stream.concat(
                Stream.concat(
                        Stream.concat(evidence, definitions), Stream.concat(issueRows, aggregates)),
                business.streamQueryRecords(view));
    }

    static LineageQueryRecordDO queryRecord(
            String view,
            LineageRecordQueryDO.Kind kind,
            long ordinal,
            LineageQueryRecordScopeDO scope,
            LineageQueryRecordSearchDO search,
            Map<String, Object> detail) {
        // ID identifies the logical record; ordinal remains the original pagination order.
        // Keep positional IDs for rows without a proven unique business identity (notably issues).
        String id =
                switch (kind) {
                    case EVIDENCE, DEFINITION -> stableQueryRecordId(view, kind, detail.get("id"));
                    case BUSINESS_SUMMARY, BUSINESS_NODE, BUSINESS_PLAN ->
                            stableQueryRecordId(view, kind, search.code(), scope.target());
                    case BUSINESS_BRANCH ->
                            stableQueryRecordId(
                                    view,
                                    kind,
                                    search.code(),
                                    detail.get("document"),
                                    detail.get("derivation_index"),
                                    detail.get("path"));
                    case BUSINESS_LINK ->
                            stableQueryRecordId(
                                    view,
                                    kind,
                                    search.code(),
                                    scope.source(),
                                    scope.target(),
                                    search.severity());
                    default -> view + ":" + kind + ":" + ordinal;
                };
        return new LineageQueryRecordDO(
                id,
                view,
                kind,
                ordinal,
                scope.source(),
                scope.target(),
                scope.sourceParent(),
                scope.targetParent(),
                search.code(),
                search.severity(),
                search.searchText(),
                detail);
    }

    static String stableQueryRecordId(
            String view, LineageRecordQueryDO.Kind kind, Object... identity) {
        try {
            return view
                    + ":"
                    + kind
                    + ":s:"
                    + LineageDigestUtils.sha256(JSON.writeValueAsBytes(identity));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot identify query record", failure);
        }
    }

    private String querySearchText(Map<String, Object> item) {
        // Map iteration can differ after a JVM restart; object field order is not a content change.
        try {
            return QUERY_JSON.writeValueAsString(item).toLowerCase(Locale.ROOT);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot serialize query record", failure);
        }
    }

    private Map<String, Object> queryLines(String view) {
        Map<String, String> scopes = new LinkedHashMap<>();
        for (var line : BusinessLine.values()) {
            scopes.put(line.code(), line.code().toUpperCase(Locale.ROOT));
        }
        Map<String, String> labels = new java.util.TreeMap<>();
        Map<String, Long> documentCounts = new HashMap<>();
        // 只排序归属元数据；若对文档流排序，会使全部正文同时物化到内存。
        for (LineageDocumentDO document : sourceDocuments) {
            var metadata = document.metadata();
            String line = String.valueOf(metadata.get("business_line"));
            documentCounts.merge(line, 1L, Long::sum);
            if (metadata.get("application") != null) {
                labels.put(
                        line,
                        metadata.get("application")
                                + " / "
                                + (String.valueOf(metadata.get("import_schema")).isBlank()
                                        ? "多 schema"
                                        : metadata.get("import_schema")));
            }
        }
        scopes.putAll(labels);
        Map<String, Long> tableCounts = new HashMap<>();
Map<String, Long> columnCounts = new HashMap<>();

        for (Node node : nodes.values()) {
            if (!node.type.equals(TABLE) && !node.type.equals(COLUMN)) {
                continue;
            }
            for (String line : node.definedLines) {
                (node.type.equals(TABLE) ? tableCounts : columnCounts).merge(line, 1L, Long::sum);
            }
        }
        List<Map<String, Object>> items = new ArrayList<>();
        scopes.forEach(
                (code, name) ->
                        items.add(
                                result(
                                        "id",
                                        code,
                                        "name",
                                        name,
                                        "documents",
                                        documentCounts.getOrDefault(code, 0L),
                                        "tables",
                                        tableCounts.getOrDefault(code, 0L),
                                        "columns",
                                        columnCounts.getOrDefault(code, 0L))));
        return result("items", items, "lineage_view", view);
    }

    public List<List<String>> cycleComponents(String graphLevel) {
        return cycles.getOrDefault(graphLevel, List.of());
    }

    public BusinessIndex business() {
        return business;
    }

    List<Map<String, Object>> relationRecords() {
        return relations;
    }

    List<Map<String, Object>> definitionRecords() {
        return derivations;
    }

    List<Integer> edgeRelationIndexes(String graphLevel, String source, String target) {
        return outgoing(graphLevel).getOrDefault(source, Map.of()).getOrDefault(target, List.of());
    }

    /** 流式遍历现有邻接索引，避免再分配一份完整连线集合。 */
    Stream<Map<String, Object>> streamQueryEdges() {
        return Stream.of(TABLE, COLUMN)
                .flatMap(
                        level ->
                                outgoing(level).entrySet().stream()
                                        .flatMap(
                                                source ->
                                                        source.getValue().entrySet().stream()
                                                                .map(
                                                                        target ->
                                                                                result(
                                                                                        "id",
                                                                                        digest(
                                                                                                source
                                                                                                        .getKey(),
                                                                                                target
                                                                                                        .getKey()),
                                                                                        "level",
                                                                                        level,
                                                                                        "source",
                                                                                        source
                                                                                                .getKey(),
                                                                                        "target",
                                                                                        target
                                                                                                .getKey(),
                                                                                        "evidence_count",
                                                                                        target.getValue()
                                                                                                .size(),
                                                                                        "value_edge",
                                                                                        level
                                                                                                        .equals(
                                                                                                                TABLE)
                                                                                                || valueEdge(
                                                                                                        source
                                                                                                                .getKey(),
                                                                                                        target
                                                                                                                .getKey())))));
    }

    List<String> childIds(String nodeId) {
        return children.getOrDefault(nodeId, List.of());
    }

    Set<String> nodeIds() {
        return java.util.Set.copyOf(nodes.keySet());
    }

    List<LineageDocumentDO> sourceDocuments() {
        return sourceDocuments;
    }

    List<LineageIssue> initialIssues() {
        return initialIssues;
    }

    ValueLineageDecider valueLineageDecider() {
        return valueLineageDecider;
    }

    LineageGraph originalGraph() {
        return original == null ? this : original;
    }

    String projectNodeId(String id) {
        return id.startsWith("column:")
                ? columnId(columnProjector.project(id.substring(7)).qualifiedName())
                : id;
    }

    boolean mappingMerged(String id) {
        return originalMemberCounts.getOrDefault(id, 1) > 1;
    }

    String originalNodeId(String id) {
        return originalIds.getOrDefault(id, id);
    }

    boolean relationSuppliesValue(int index) {
        return index >= 0
                && index < relationDecisions.size()
                && relationDecisions.get(index).suppliesTargetValue();
    }

    private void addDocument(LineageDocumentDO document, Map<String, Set<String>> targetDocuments) {
        String businessLine =
                String.valueOf(document.metadata().getOrDefault("business_line", "east"));
        for (int derivationIndex = 0;
                derivationIndex < document.derivations().size();
                derivationIndex++) {
            Derivation derivation = document.derivations().get(derivationIndex);
            String originalTarget = columnId(derivation.target());
            String target = addColumn(derivation.target(), true);
            targetDocuments
                    .computeIfAbsent(target, key -> new HashSet<>())
                    .add(document.datasetId());
            if (needsSourceReview(derivation)) {
                updateNode(target, node -> node.unresolved = true);
            }
            List<LineageSource> projectedSources =
                    derivation.sources().stream().map(this::projectSource).toList();
            String derivationId = digest(document.datasetId(), derivationIndex);
            Map<String, Object> definition =
                    result(
                            "id",
                            derivationId,
                            "document",
                            document.datasetId(),
                            "index",
                            derivationIndex,
                            "target",
                            target,
                            "script_name",
                            document.scriptName(),
                            "sources",
                            projectedSources,
                            "transform_logic",
                            derivation.transformLogic(),
                            "metadata",
                            derivation.metadata(),
                            "business_line",
                            businessLine);
            if (projected) {
                definition.put("original_target", originalTarget);
                definition.put("original_sources", derivation.sources());
                definition.put("mapping_applied", mappingApplied(originalTarget, target));
            }
            byTarget.computeIfAbsent(target, key -> new ArrayList<>()).add(derivations.size());
            derivations.add(GraphRecord.definition(definition, projected));
            Set<String> reviewedLogic = new HashSet<>();
            List<Map<String, Object>> derivationRelations = new ArrayList<>();
            for (int sourceIndex = 0; sourceIndex < derivation.sources().size(); sourceIndex++) {
                LineageSource source = derivation.sources().get(sourceIndex);
                String originalSource =
                        source.kind() == SourceKind.COLUMN
                                ? columnId(source.ref())
                                : constantId(source.value());
                String sourceId =
                        source.kind() == SourceKind.COLUMN
                                ? addColumn(source.ref(), false)
                                : addConstant(source.value());
                String logicPath = resolveLogicPath(derivation.transformLogic(), source.path());
                Map<String, Object> relation =
                        result(
                                "id",
                                digest(document.datasetId(), derivationIndex, sourceIndex),
                                "source",
                                sourceId,
                                "target",
                                target,
                                "document",
                                document.datasetId(),
                                "derivation_id",
                                derivationId,
                                "derivation_index",
                                derivationIndex,
                                "source_index",
                                sourceIndex,
                                "path",
                                source.path(),
                                "logic_path",
                                logicPath,
                                "logic_inherited",
                                logicPath != null && !logicPath.equals(source.path()),
                                "logic",
                                logicPath == null
                                        ? Map.of()
                                        : derivation.transformLogic().get(logicPath),
                                "metadata",
                                derivation.metadata(),
                                "script_name",
                                document.scriptName(),
                                "business_line",
                                businessLine);
                if (projected) {
                    relation.put("original_source", originalSource);
                    relation.put("original_target", originalTarget);
                    relation.put(
                            "mapping_applied",
                            mappingApplied(originalSource, sourceId)
                                    || mappingApplied(originalTarget, target));
                }
                derivationRelations.add(relation);
            }
            boolean reuseAssessment = canReuseAssessment(derivationRelations);
            List<ValueLineageDecision> decisions =
                    reuseAssessment
                            ? original.relationDecisions.subList(
                                    relations.size(), relations.size() + derivationRelations.size())
                            : valueLineageDecider.assessDerivation(
                                    derivationRelations.stream()
                                            .map(Collections::unmodifiableMap)
                                            .toList(),
                                    derivation.transformLogic());
            for (int index = 0; index < derivationRelations.size(); index++) {
                Map<String, Object> relation = derivationRelations.get(index);
                ValueLineageDecision decision = decisions.get(index);
                String logicPath = String.valueOf(relation.get("logic_path"));
                LineageSource source = derivation.sources().get(index);
                String sourceId = String.valueOf(relation.get("source"));
                int relationIndex = relations.size();
                relation.put(
                        "sql_analysis",
                        reuseAssessment
                                ? original.relations.get(relationIndex).get("sql_analysis")
                                : decision.toMap());
                if (!decision.correction().isEmpty()) {
                    relation.put("value_lineage_correction", decision.correction());
                }
                relationDecisions.add(decision);
                if (decision.requiresReview() && reviewedLogic.add(String.valueOf(logicPath))) {
                    issues.add(
                            LineageIssue.of(
                                            "SQL_ANALYSIS_FALLBACK",
                                            "SQL 未完成值来源判定，已保留 JSON 显式血缘，请核查原始 SQL 与来源。",
                                            document.datasetId(),
                                            "/derivations/"
                                                    + derivationIndex
                                                    + "/transform_logic/"
                                                    + String.valueOf(logicPath)
                                                            .replace("~", "~0")
                                                            .replace("/", "~1"),
                                            LineageIssue.Severity.WARNING)
                                    .with("target", derivation.target())
                                    .with("path", logicPath)
                                    .with("reason", decision.reason())
                                    .with("dialect", decision.dialect())
                                    .with("retained_explicit_sources", true));
                }
                relations.add(GraphRecord.relation(relation, projected));
                addEdge(COLUMN, sourceId, target, relationIndex);
                if (source.kind() == SourceKind.COLUMN) {
                    addEdge(
                            TABLE,
                            requiredNode(sourceId).parentId,
                            requiredNode(target).parentId,
                            relationIndex);
                }
            }
        }
    }

    private boolean canReuseAssessment(List<Map<String, Object>> candidates) {
        if (!sameOriginalDocuments
                || original.valueLineageDecider != valueLineageDecider
                || !valueLineageDecider.canReuseAssessmentForProjection()
                || relations.size() + candidates.size() > original.relations.size()) {
            return false;
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (!Objects.equals(
                    candidates.get(i).get("id"),
                    original.relations.get(relations.size() + i).get("id"))) {
                return false;
            }
        }
        return true;
    }

    private void finalizeSnapshot(Map<String, Set<String>> targetDocuments) {
        for (Map<String, Object> definition : derivations) {
            @SuppressWarnings("unchecked")
            List<LineageSource> sources = (List<LineageSource>) definition.get("sources");
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> logic =
                    (Map<String, Map<String, Object>>) definition.get("transform_logic");
            if (sources.isEmpty() && !logic.isEmpty()) {
                String target = String.valueOf(definition.get("target"));
                Map<String, List<Integer>> neighbors =
                        columnOutgoing.getOrDefault(target, Map.of());
                int downstreamCount = neighbors.size() - (neighbors.containsKey(target) ? 1 : 0);
                if (downstreamCount > 0) {
                    updateNode(target, node -> node.sourceReviewRequired = true);
                    updateNode(
                            requiredNode(target).parentId,
                            node -> node.sourceReviewRequired = true);
                }
                issues.add(emptySourceIssue(definition, target, downstreamCount));
            }
        }
        for (Node node : List.copyOf(nodes.values())) {
            if (!node.type.equals(COLUMN)) {
                continue;
            }
            children.computeIfAbsent(node.parentId, key -> new ArrayList<>()).add(node.id);
            if (node.unresolved) {
                updateNode(node.parentId, parent -> parent.unresolved = true);
            }
            if (!node.defined) {
                issues.add(
                        LineageIssue.of(
                                        "EXTERNAL_SOURCE",
                                        "来源字段未在已导入目标中定义。",
                                        null,
                                        node.id,
                                        LineageIssue.Severity.INFO)
                                .with("target", node.qualifiedName));
            }
        }
        targetDocuments.forEach(
                (target, documents) -> {
                    if (documents.size() > 1) {
                        issues.add(
                                LineageIssue.of(
                                                "CROSS_DOCUMENT_TARGET",
                                                "字段分布在多份文档。",
                                                null,
                                                target,
                                                LineageIssue.Severity.INFO)
                                        .with("documents", documents.stream().sorted().toList()));
                    }
                });
        cycles.put(TABLE, findCycleComponents(tableOutgoing, tableIncoming));
        cycles.put(COLUMN, findCycleComponents(columnOutgoing, columnIncoming));
        for (Map.Entry<String, List<List<String>>> entry : cycles.entrySet()) {
            Set<String> multi = new HashSet<>();
            for (List<String> component : entry.getValue()) {
                if (component.size() > 1) {
                    multi.addAll(component);
                }
                component.forEach(id -> updateNode(id, node -> node.cyclic = true));
                issues.add(
                        LineageIssue.of(
                                        "CYCLE",
                                        entry.getKey() + " 图包含循环依赖。",
                                        null,
                                        component.get(0),
                                        LineageIssue.Severity.WARNING)
                                .with("nodes", component)
                                .with("level", entry.getKey()));
            }
            multiNodeCycleMembers.put(entry.getKey(), multi);
        }
        Map<String, Set<String>> defined = new HashMap<>();
        Map<String, Set<String>> referenced = new HashMap<>();
        for (Map<String, Object> definition : derivations) {
            addLine(
                    defined,
                    String.valueOf(definition.get("target")),
                    String.valueOf(definition.get("business_line")));
            addLine(
                    defined,
                    requiredNode(String.valueOf(definition.get("target"))).parentId,
                    String.valueOf(definition.get("business_line")));
        }
        for (Map<String, Object> relation : relations) {
            String source = String.valueOf(relation.get("source"));
            String line = String.valueOf(relation.get("business_line"));
            addLine(referenced, source, line);
            if (requiredNode(source).parentId != null) {
                addLine(referenced, requiredNode(source).parentId, line);
            }
        }
        nodes.values()
                .forEach(
                        node -> {
                            node.definedLines.addAll(
                                    defined.getOrDefault(node.id, Set.of()).stream()
                                            .sorted()
                                            .toList());
                            node.referencedLines.addAll(
                                    referenced.getOrDefault(node.id, Set.of()).stream()
                                            .sorted()
                                            .toList());
                            nodes.put(node.id, node);
                        });
    }

    private String addColumn(String reference, boolean defined) {
        String original = reference.toUpperCase(Locale.ROOT);
        ColumnProjection projection = columnProjector.project(original);
        String ref = projection.qualifiedName().toUpperCase(Locale.ROOT);
        int fieldSeparator = ref.lastIndexOf("::");
        String table = projection.parentTable().toUpperCase(Locale.ROOT);
        String column = ref.substring(fieldSeparator + 2);
        int namespaceSeparator = table.lastIndexOf('.');
        String namespace = namespaceSeparator < 0 ? "" : table.substring(0, namespaceSeparator);
        String tableName = namespaceSeparator < 0 ? table : table.substring(namespaceSeparator + 1);
        String tableId = "table:" + table;
        String columnId = "column:" + ref;
        Node tableNode =
                nodes.computeIfAbsent(
                        tableId,
                        key -> new Node(tableId, TABLE, tableName, table, namespace, null, null));
        Node columnNode =
                nodes.computeIfAbsent(
                        columnId,
                        key -> new Node(columnId, COLUMN, column, ref, namespace, tableId, null));
        if (defined) {
            tableNode.defined = true;
            columnNode.defined = true;
            nodes.put(tableId, tableNode);
            nodes.put(columnId, columnNode);
        }
        return columnId;
    }

    private LineageSource projectSource(LineageSource source) {
        if (!projected || source.kind() != SourceKind.COLUMN) {
            return source;
        }
        ColumnProjection projection =
                columnProjector.project(source.ref().toUpperCase(Locale.ROOT));
        return LineageSource.column(projection.qualifiedName(), source.path());
    }

    private boolean mappingApplied(String originalId, String projectedId) {
        if (!originalId.equals(projectedId)) {
            return true;
        }
        if (!projectedId.startsWith("column:")) {
            return false;
        }
        String original = originalId.substring("column:".length());
        String originalTable = original.substring(0, original.lastIndexOf("::"));
        return !requiredNode(projectedId).parentId.equals("table:" + originalTable);
    }

    private String addConstant(String value) {
        String id = constantId(value);
        nodes.computeIfAbsent(
                id,
                key ->
                        new Node(
                                id,
                                CONSTANT,
                                value == null || value.isEmpty() ? "''" : value,
                                "CONST:" + value,
                                "CONST",
                                null,
                                value));
        updateNode(id, node -> node.defined = true);
        return id;
    }

    private static String columnId(String reference) {
        return "column:" + reference.toUpperCase(Locale.ROOT);
    }

    private String constantId(String value) {
        return "constant:" + digest(value);
    }

    private void addEdge(String graphLevel, String source, String target, int relationIndex) {
        Map<String, Map<String, List<Integer>>> outgoing = outgoing(graphLevel);
        Map<String, Map<String, List<Integer>>> incoming = incoming(graphLevel);
        List<Integer> evidence =
                outgoing.computeIfAbsent(source, key -> new HashMap<>())
                        .computeIfAbsent(target, key -> new ArrayList<>());
        evidence.add(relationIndex);
        incoming.computeIfAbsent(target, key -> new HashMap<>()).put(source, evidence);
    }

    private Traversal walk(
            String root,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            EdgePredicate edgeAllowed) {
        Map<String, Map<String, List<Integer>>> adjacency =
                direction.equals("upstream") ? incoming(level(root)) : outgoing(level(root));
        Map<String, Integer> distance = new LinkedHashMap<>();
        Map<String, String> parent = new HashMap<>();
        Set<String> reasons = new TreeSet<>();
        Set<String> boundary = new TreeSet<>();
        Deque<String> queue = new ArrayDeque<>();
        distance.put(root, 0);
        queue.add(root);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            for (String neighbor :
                    new TreeSet<>(adjacency.getOrDefault(current, Map.of()).keySet())) {
                String source = direction.equals("upstream") ? neighbor : current;
                String target = direction.equals("upstream") ? current : neighbor;
                if (edgeAllowed != null && !edgeAllowed.test(source, target, direction)) {
                    continue;
                }
                if (!includeConstants && requiredNode(neighbor).type.equals(CONSTANT)) {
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
        return new Traversal(distance, parent, reasons, boundary);
    }

    private List<List<String>> findCycleComponents(
            Map<String, Map<String, List<Integer>>> outgoing,
            Map<String, Map<String, List<Integer>>> incoming) {
        Set<String> vertices = new TreeSet<>();
        vertices.addAll(outgoing.keySet());
        vertices.addAll(incoming.keySet());
        Set<String> seen = new HashSet<>();
        List<String> order = new java.util.ArrayList<>();
        for (String root : vertices.stream().sorted(Comparator.naturalOrder()).toList()) {
            if (!seen.add(root)) {
                continue;
            }
            List<DepthFrame> stack = new java.util.ArrayList<>();
            stack.add(new DepthFrame(root, sortedNeighbors(outgoing, root)));
            while (!stack.isEmpty()) {
                int top = stack.size() - 1;
                DepthFrame frame = stack.get(top);
                if (frame.position >= frame.neighbors.size()) {
                    order.add(frame.node);
                    stack.remove(top);
                    continue;
                }
                String child = frame.neighbors.get(frame.position++);
                stack.set(top, frame);
                if (seen.add(child)) {
                    stack.add(new DepthFrame(child, sortedNeighbors(outgoing, child)));
                }
            }
        }
        Set<String> assigned = new HashSet<>();
        List<List<String>> components = new java.util.ArrayList<>();
        for (int position = order.size() - 1; position >= 0; position--) {
            String root = order.get(position);
            if (!assigned.add(root)) {
                continue;
            }
            List<String> component = new java.util.ArrayList<>();
            List<String> stack = new java.util.ArrayList<>();
            stack.add(root);
            while (!stack.isEmpty()) {
                String current = stack.remove(stack.size() - 1);
                component.add(current);
                for (String parent : incoming.getOrDefault(current, Map.of()).keySet()) {
                    if (assigned.add(parent)) {
                        stack.add(parent);
                    }
                }
            }
            if (component.size() > 1 || outgoing.getOrDefault(root, Map.of()).containsKey(root)) {
                components.add(component.stream().sorted(Comparator.naturalOrder()).toList());
            }
        }
        return java.util.List.copyOf(components);
    }

    private List<String> sortedNeighbors(
            Map<String, Map<String, List<Integer>>> adjacency, String node) {
        var neighbors = adjacency.getOrDefault(node, Map.of()).keySet();
        return neighbors.size() <= 64
                ? neighbors.stream().sorted().toList()
                : neighbors.stream().sorted(Comparator.naturalOrder()).toList();
    }

    private Map<String, Object> evidenceItem(int index) {
        Map<String, Object> item = new LinkedHashMap<>(relations.get(index));
        item.put(
                "source_display_name",
                ScopedReference.plain(
                        requiredNode(String.valueOf(item.get("source"))).qualifiedName));
        item.put(
                "target_display_name",
                ScopedReference.plain(
                        requiredNode(String.valueOf(item.get("target"))).qualifiedName));
        return item;
    }

    private boolean matchesText(Object value, String query) {
        try {
            return JSON.writeValueAsString(value).toLowerCase(Locale.ROOT).contains(query);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize graph record", exception);
        }
    }

    private Map<String, Object> edge(String graphLevel, String source, String target) {
        return result(
                "id",
                digest(source, target),
                "source",
                source,
                "target",
                target,
                "evidence_count",
                outgoing(graphLevel).get(source).get(target).size());
    }

    private Map<String, Map<String, List<Integer>>> outgoing(String graphLevel) {
        return graphLevel.equals(TABLE) ? tableOutgoing : columnOutgoing;
    }

    private Map<String, Map<String, List<Integer>>> incoming(String graphLevel) {
        return graphLevel.equals(TABLE) ? tableIncoming : columnIncoming;
    }

    private String level(String nodeId) {
        return requiredNode(nodeId).type.equals(TABLE) ? TABLE : COLUMN;
    }

    private Node requiredNode(String nodeId) {
        Node node = nodes.get(nodeId);
        if (node == null) {
            throw new IllegalArgumentException("Unknown lineage node: " + nodeId);
        }
        return node;
    }

    private void updateNode(String id, java.util.function.Consumer<Node> change) {
        Node node = requiredNode(id);
        change.accept(node);
        nodes.put(id, node);
    }

    private LineageIssue emptySourceIssue(
            Map<String, Object> definition, String target, int downstreamCount) {
        boolean used = downstreamCount > 0;
        return LineageIssue.of(
                        used ? "EMPTY_SOURCES_USED" : "EMPTY_SOURCES",
                        used ? "字段有加工逻辑但没有来源，且已被其他字段引用。" : "字段有加工逻辑但没有来源。",
                        String.valueOf(definition.get("document")),
                        "/derivations/" + definition.get("index"),
                        used ? LineageIssue.Severity.WARNING : LineageIssue.Severity.INFO)
                .with("target", requiredNode(target).qualifiedName)
                .with("downstream_count", downstreamCount);
    }

    private boolean needsSourceReview(Derivation derivation) {
        return derivation.sources().isEmpty() && !derivation.transformLogic().isEmpty();
    }

    private String resolveLogicPath(Map<String, Map<String, Object>> logic, String path) {
        String current = path;
        while (current != null) {
            if (logic.containsKey(current)) {
                return current;
            }
            int separator = current.lastIndexOf('-');
            current = separator < 0 ? null : current.substring(0, separator);
        }
        return null;
    }

    private int minimumDistance(Map<String, Object> item) {
        return Arrays.asList(item.get("upstream_distance"), item.get("downstream_distance"))
                .stream()
                .filter(Objects::nonNull)
                .mapToInt(value -> (Integer) value)
                .min()
                .orElse(Integer.MAX_VALUE);
    }

    private int edgeCount(Map<String, Map<String, List<Integer>>> adjacency) {
        return adjacency.values().stream().mapToInt(Map::size).sum();
    }

    private void addLine(Map<String, Set<String>> index, String node, String line) {
        index.computeIfAbsent(node, key -> new HashSet<>()).add(line);
    }

    private String digest(Object... values) {
        StringBuilder tuple = new StringBuilder(64).append('[');
        // 编码器仅在本次调用内使用，查询线程之间互不共享，也不保留输入缓冲区。
        JsonStringEncoder encoder = new JsonStringEncoder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                tuple.append(", ");
            }
            Object value = values[i];
            if (value instanceof String text) {
                tuple.append('"');
                encoder.quoteAsString(text, tuple);
                tuple.append('"');
            } else if (value == null || value instanceof Integer || value instanceof Long) {
                tuple.append(value);
            } else {
                try {
                    tuple.append(JSON.writeValueAsString(value));
                } catch (JsonProcessingException exception) {
                    throw new IllegalStateException(
                            "Cannot create stable graph identifier", exception);
                }
            }
        }
        return LineageDigestUtils.sha256(tuple.append(']').toString());
    }

    private String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private static final class Node implements java.io.Serializable {
        private final String id;
        private final String type;
        private final String name;
        private final String qualifiedName;
        private final String namespace;
        private final String parentId;
        private final String value;
        private final List<String> definedLines = new java.util.ArrayList<>();
        private final List<String> referencedLines = new java.util.ArrayList<>();
        private boolean defined;
        private boolean unresolved;
        private boolean sourceReviewRequired;
        private boolean cyclic;

        private Node(
                String id,
                String type,
                String name,
                String qualifiedName,
                String namespace,
                String parentId,
                String value) {
            this.id = id;
            this.type = type;
            this.name = name;
            this.qualifiedName = qualifiedName;
            this.namespace = namespace;
            this.parentId = parentId;
            this.value = value;
        }

        private Map<String, Object> toMap() {
            Map<String, Object> map =
                    result(
                            "id",
                            id,
                            "type",
                            type,
                            "name",
                            name,
                            "qualified_name",
                            ScopedReference.plain(qualifiedName),
                            "namespace",
                            ScopedReference.plain(namespace),
                            "parent_id",
                            parentId,
                            "defined",
                            defined,
                            "unresolved",
                            unresolved,
                            "source_review_required",
                            sourceReviewRequired,
                            "cyclic",
                            cyclic,
                            "defined_lines",
                            List.copyOf(definedLines),
                            "referenced_lines",
                            List.copyOf(referencedLines));
            if (!type.equals(CONSTANT) && !ScopedReference.application(qualifiedName).isEmpty()) {
                map.put("application", ScopedReference.application(qualifiedName));
                map.put(
                        "schema",
                        com.icbc.val.domain.model.lineage.catalog.QualifiedReference.parse(
                                        ScopedReference.plain(qualifiedName))
                                .schema());
            }
            if (type.equals(CONSTANT)) {
                map.put("value", value);
            }
            return map;
        }
    }

    private static final class DepthFrame implements java.io.Serializable {
        private final String node;
        private final List<String> neighbors;
        private int position;

        private DepthFrame(String node, List<String> neighbors) {
            this.node = node;
            this.neighbors = neighbors;
        }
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
