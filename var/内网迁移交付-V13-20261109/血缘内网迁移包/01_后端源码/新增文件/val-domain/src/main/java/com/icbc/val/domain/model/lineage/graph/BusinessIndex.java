package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageQueryRecordScopeDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordSearchDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.enums.SourceKind;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO.Kind;
import java.util.stream.Stream;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 把业务标签关联到已有加工路径，只补充业务归属，不创建新的血缘连线。 */
public final class BusinessIndex {

    static final Set<String> BUSINESS_FIELDS =
            Set.of(
                    "YWGSBM",
                    "YSGSBM",
                    "YWBQ",
                    "BIZ_LABEL",
                    "BIZ_LABEL_DESC",
                    "BUSINESS_LABEL",
                    "BUSINESS_LABEL_DESC",
                    "TECH_LABEL",
                    "TECH_LABEL_DESC",
                    "TECH_LABLE",
                    "TECH_LABLE_DESC",
                    "BIZ_LABLE",
                    "BIZ_LABLE_DESC",
                    "JSBQ");
    private static final Pattern QUALIFIED_REFERENCE =
            Pattern.compile("(?i)(?:[A-Z_][\\w$]*\\.)*([A-Z_][\\w$]*)");
    private static final String SQL_IDENTIFIER = "(?:[A-Za-z_][\\w$]*|\"[^\"]+\")";
    private static final Pattern BUSINESS_REFERENCE =
            Pattern.compile(
                    "(?i)(?:"
                            + SQL_IDENTIFIER
                            + "\\s*\\.\\s*)*\"?(?:"
                            + String.join("|", BUSINESS_FIELDS)
                            + ")\"?(?:\\s+(?:AS\\s+)?"
                            + SQL_IDENTIFIER
                            + ")?");
    private static final Pattern RULE =
            Pattern.compile(
                    "(?i)\\b(?:CASE|SELECT|WHEN|THEN|ELSE|END|NULL)\\b|[A-Za-z_]\\w*\\s*\\(|\\|\\|");

    private final LineageGraph graph;
    private final Map<String, Set<String>> targets = new TreeMap<>();
    private final Map<String, Map<String, Set<String>>> tableTargets = new TreeMap<>();
    private final Map<String, List<Map<String, Object>>> branches = new TreeMap<>();
    private final Map<String, Set<Integer>> relationIndexes = new TreeMap<>();
    private final Map<Integer, Map<String, Map<String, Object>>> resolutions = new HashMap<>();
    private final Map<String, List<Integer>> definitionsByTarget = new HashMap<>();
    private final Map<String, Integer> definitionPositions = new HashMap<>();
    private final Map<Integer, List<Integer>> definitionRelations = new HashMap<>();
    private final Map<List<String>, Scope> provenScopes = new ConcurrentHashMap<>();

    BusinessIndex(LineageGraph graph) {
        this.graph = graph;
        for (int index = 0; index < graph.definitionRecords().size(); index++) {
            Map<String, Object> definition = graph.definitionRecords().get(index);
            String target =
                    text(definition.getOrDefault("original_target", definition.get("target")));
            definitionsByTarget
                    .computeIfAbsent(target.toUpperCase(Locale.ROOT), key -> new ArrayList<>())
                    .add(index);
            definitionPositions.put(text(definition.get("id")), index);
        }
        BusinessLabelResolver resolver =
                graph.originalGraph() == graph
                        ? new BusinessLabelResolver(
                                graph.definitionRecords(), graph.valueLineageDecider())
                        : null;
        for (int index = 0; index < graph.definitionRecords().size(); index++) {
            Map<String, Map<String, Object>> resolved =
                    resolver == null
                            ? graph.originalGraph().business().resolutions.get(index)
                            : resolveDefinition(index, resolver);
            resolutions.put(index, resolved);
            registerBranches(index, resolved);
        }
        for (int index = 0; index < graph.relationRecords().size(); index++) {
            Map<String, Object> relation = graph.relationRecords().get(index);
            int definitionIndex = definitionIndex(relation);
            definitionRelations
                    .computeIfAbsent(definitionIndex, key -> new ArrayList<>())
                    .add(index);
            Map<String, Object> detail =
                    resolutions
                            .getOrDefault(definitionIndex, Map.of())
                            .get(text(relation.get("path")));
            if (detail == null || !acceptedStatus(text(detail.get("status")))) {
                continue;
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> labels = (List<Map<String, Object>>) detail.get("labels");
            List<String> names =
                    labels.stream()
                            .map(label -> text(label.get("name")))
                            .filter(name -> !name.isBlank())
                            .distinct()
                            .sorted()
                            .toList();
            if (names.isEmpty()) {
                continue;
            }
            for (String name : names) {
                relationIndexes.computeIfAbsent(name, key -> new LinkedHashSet<>()).add(index);
            }
        }
    }

    public Set<Integer> relationIndexes(String name, String root) {
        Set<Integer> indexes = new LinkedHashSet<>(relationIndexes.getOrDefault(name, Set.of()));
        if (root != null && !root.isBlank()) {
            indexes.removeIf(
                    index -> !text(graph.relationRecords().get(index).get("target")).equals(root));
        }
        return indexes;
    }

    public Set<Integer> evidenceIndexes(String name, String root, String scopeMode) {
        requireScopeMode(scopeMode);
        if (scopeMode.equals("proven") && root != null && root.startsWith("column:")) {
            Scope scope = provenScope(name, root);
            if (scope.status().equals("applied")) {
                Set<Integer> selected = new LinkedHashSet<>();
                scope.constraints().values().forEach(selected::addAll);
                return selected;
            }
        }
        return relationIndexes(name, root);
    }

    public int edgeBusinessCount(
            String level, String source, String target, String name, String root) {
        Set<Integer> allowed = relationIndexes(name, root);
        return (int)
                graph.edgeRelationIndexes(level, source, target).stream()
                        .filter(allowed::contains)
                        .count();
    }

    public Map<String, Object> edgeBusinessBreakdown(
            String level, String source, String target, String name, String root) {
        int count = edgeBusinessCount(level, source, target, name, root);
        return result(
                "business_match_count",
                count,
                "business_direct_count",
                count,
                "business_inherited_count",
                0);
    }

    public Map<String, Object> diagnostics(String root, int offset, int limit) {
        List<String> targetIds =
                text(graph.node(root).get("type")).equals("table")
                        ? graph.childIds(root)
                        : List.of(root);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<Integer, Map<String, Map<String, Object>>> entry : resolutions.entrySet()) {
            Map<String, Object> definition = graph.definitionRecords().get(entry.getKey());
            if (!targetIds.contains(text(definition.get("target")))) {
                continue;
            }
            entry.getValue()
                    .forEach(
                            (path, detail) -> {
                                if (text(detail.get("kind")).equals("blank")
                                        && ((List<?>) detail.get("labels")).isEmpty()
                                        && ((List<?>) detail.get("issues")).isEmpty()) {
                                    return;
                                }
                                Map<String, Object> row = new LinkedHashMap<>(detail);
                                row.put("document", definition.get("document"));
                                row.put("target", definition.get("target"));
                                row.put("path", path);
                                rows.add(row);
                            });
        }
        rows.sort(
                Comparator.comparing(
                        row -> text(row.get("document")) + "\0" + text(row.get("path"))));
        Map<String, Long> counts = new TreeMap<>();
        rows.forEach(row -> counts.merge(text(row.get("status")), 1L, Long::sum));
        return result(
                "root",
                root,
                "total",
                rows.size(),
                "offset",
                offset,
                "status_counts",
                counts,
                "items",
                rows.stream().skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList());
    }

    public Map<String, Object> summary(String name, String root) {
        List<Map<String, Object>> selected = records(name, root);
        Set<String> fields = new HashSet<>();
        Set<String> tables = new HashSet<>();
        selected.forEach(
                branch -> {
                    String target = text(branch.get("target"));
                    fields.add(target);
                    tables.add(text(graph.node(target).get("parent_id")));
                });
        return result(
                "name",
                name,
                "table_count",
                tables.size(),
                "field_count",
                fields.size(),
                "branch_count",
                selected.size(),
                "evidence_count",
                relationIndexes(name, root).size(),
                "branches_without_sources",
                selected.stream()
                        .filter(branch -> ((Number) branch.get("source_count")).intValue() == 0)
                        .count(),
                "candidate_branch_count",
                selected.stream()
                        .filter(
                                branch ->
                                        Set.of("candidate", "partial")
                                                .contains(text(branch.get("label_status"))))
                        .count());
    }

    public Map<String, Object> catalog(String query, int offset, int limit, String root) {
        String needle = text(query).toLowerCase(Locale.ROOT);
        List<String> names =
                targets.keySet().stream()
                        .filter(name -> name.toLowerCase(Locale.ROOT).contains(needle))
                        .filter(name -> root == null || root.isBlank() || matches(name, root))
                        .sorted()
                        .toList();
        List<Map<String, Object>> items =
                names.stream()
                        .skip(Math.max(0, offset))
                        .limit(Math.max(0, limit))
                        .map(name -> summary(name, root))
                        .toList();
        return result("total", names.size(), "offset", offset, "root", text(root), "items", items);
    }

    public List<Map<String, Object>> records(String name, String root) {
        return branches.getOrDefault(name, List.of()).stream()
                .filter(
                        branch ->
                                root == null
                                        || root.isBlank()
                                        || text(branch.get("target")).equals(root)
                                        || text(graph.node(text(branch.get("target")))
                                                        .get("parent_id"))
                                                .equals(root))
                .toList();
    }

    public boolean matches(String name, String nodeId) {
        return targets.getOrDefault(name, Set.of()).contains(nodeId)
                || tableTargets.getOrDefault(name, Map.of()).containsKey(nodeId);
    }

    public Set<String> matchingNodeIds(String name) {
        Set<String> result = new LinkedHashSet<>(targets.getOrDefault(name, Set.of()));
        result.addAll(tableTargets.getOrDefault(name, Map.of()).keySet());
        return Set.copyOf(result);
    }

    public Map<String, Object> nodeInfo(String name, String nodeId) {
        Set<String> fields = tableTargets.getOrDefault(name, Map.of()).get(nodeId);
        int fieldCount;
        if (fields == null) {
            if (targets.getOrDefault(name, Set.of()).contains(nodeId)) {
                fieldCount = 1;
            } else {
                fieldCount = 0;
            }
        } else {
            fieldCount = fields.size();
        }
        long branchCount = records(name, nodeId).size();
        long evidenceCount =
                relationIndexes(name, "").stream()
                        .filter(
                                index -> {
                                    Map<String, Object> relation =
                                            graph.relationRecords().get(index);
                                    return text(relation.get("target")).equals(nodeId)
                                            || text(graph.node(text(relation.get("target")))
                                                            .get("parent_id"))
                                                    .equals(nodeId);
                                })
                        .count();
        return result(
                "business_match",
                matches(name, nodeId),
                "business_field_count",
                fieldCount,
                "business_branch_count",
                branchCount,
                "business_evidence_count",
                evidenceCount);
    }

    public Map<String, Object> annotate(Map<String, Object> data, String name) {
        if (name == null || name.isBlank()) {
            return data;
        }
        String level = text(data.get("level"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceNodes = (List<Map<String, Object>>) data.get("nodes");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceEdges = (List<Map<String, Object>>) data.get("edges");
        List<Map<String, Object>> nodes =
                sourceNodes.stream()
                        .map(
                                node -> {
                                    Map<String, Object> item = new LinkedHashMap<>(node);
                                    item.putAll(nodeInfo(name, text(node.get("id"))));
                                    return item;
                                })
                        .toList();
        List<Map<String, Object>> edges =
                sourceEdges.stream()
                        .map(
                                edge -> {
                                    Map<String, Object> item = new LinkedHashMap<>(edge);
                                    item.putAll(
                                            edgeBusinessBreakdown(
                                                    level,
                                                    text(edge.get("source")),
                                                    text(edge.get("target")),
                                                    name,
                                                    ""));
                                    return item;
                                })
                        .toList();
        Map<String, Object> result = new LinkedHashMap<>(data);
        result.put("nodes", nodes);
        result.put("edges", edges);
        result.put("business_tag", name);
        result.put("business_scope", "object_lineage_with_explicit_branch_highlights");
        result.put("business_propagated", false);
        result.put("business_summary", summary(name, ""));
        return result;
    }

    public Map<String, Object> branchList(String name, String root, int offset, int limit) {
        List<Map<String, Object>> selected = records(name, root);
        return result(
                "tag",
                name,
                "root",
                root,
                "total",
                selected.size(),
                "offset",
                offset,
                "items",
                selected.stream().skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList());
    }

    /** 逐个计算标签；依据来自完整发布版本，避免请求缓存随标签数量持续增长。 */
    Stream<LineageQueryRecordDO> streamQueryRecords(String view) {
        AtomicLong ordinal = new AtomicLong();
        var labels =
                targets.keySet().stream()
                        .flatMap(
                                name -> {
                                    Map<String, QuerySummary> groups = new TreeMap<>();
                                    groups.put("", new QuerySummary());
                                    List<Map<String, Object>> rows =
                                            branches.getOrDefault(name, List.of());
                                    for (var row : rows) {
                                        String target = text(row.get("target"));
String table = text(graph.node(target).get("parent_id"));

                                        for (String root : List.of("", target, table)) {
                                            groups.computeIfAbsent(root, key -> new QuerySummary())
                                                    .branch(row, target, table);
                                        }
                                    }
                                    for (int index : relationIndexes.getOrDefault(name, Set.of())) {
                                        var row = graph.relationRecords().get(index);
                                        String target = text(row.get("target"));
String table = text(graph.node(target).get("parent_id"));

                                        groups.get("").evidence++;
                                        groups.get(target).evidence++;
                                        groups.get(target).nodeEvidence++;
                                        groups.get(table).nodeEvidence++;
                                    }
                                    var summaries =
                                            groups.entrySet().stream()
                                                    .flatMap(
                                                            entry -> {
                                                                String root = entry.getKey();
                                                                QuerySummary summary =
                                                                        entry.getValue();
                                                                var catalog =
                                                                        queryRecord(
                                                                                view,
                                                                                Kind
                                                                                        .BUSINESS_SUMMARY,
                                                                                ordinal,
                                                                                new LineageQueryRecordScopeDO(
                                                                                        null, root,
                                                                                        null),
                                                                                new LineageQueryRecordSearchDO(
                                                                                        name,
                                                                                        "",
                                                                                        name
                                                                                                .toLowerCase(
                                                                                                        Locale
                                                                                                                .ROOT)),
                                                                                summary.summary(
                                                                                        name));
                                                                if (root.isEmpty()) {
                                                                    return Stream.of(catalog);
                                                                }
                                                                var node =
                                                                        queryRecord(
                                                                                view,
                                                                                Kind.BUSINESS_NODE,
                                                                                ordinal,
                                                                                new LineageQueryRecordScopeDO(
                                                                                        null, root,
                                                                                        null),
                                                                                new LineageQueryRecordSearchDO(
                                                                                        name, "",
                                                                                        ""),
                                                                                summary.nodeInfo(
                                                                                        root));
                                                                if (!root.startsWith("column:")) {
                                                                    return Stream.of(catalog, node);
                                                                }
                                                                Scope scope =
                                                                        proveScope(name, root);
                                                                var plan =
                                                                        queryRecord(
                                                                                view,
                                                                                Kind.BUSINESS_PLAN,
                                                                                ordinal,
                                                                                new LineageQueryRecordScopeDO(
                                                                                        null, root,
                                                                                        null),
                                                                                new LineageQueryRecordSearchDO(
                                                                                        name, "",
                                                                                        ""),
                                                                                result(
                                                                                        "status",
                                                                                        scope
                                                                                                .status(),
                                                                                        "reason",
                                                                                        scope
                                                                                                .reason(),
                                                                                        "proofs",
                                                                                        scope
                                                                                                .proofs(),
                                                                                        "constrained_targets",
                                                                                        scope
                                                                                                .constraints()
                                                                                                .keySet()
                                                                                                .stream()
                                                                                                .sorted()
                                                                                                .toList()));
                                                                var selected =
                                                                        scope.status()
                                                                                        .equals(
                                                                                                "applied")
                                                                                ? scope
                                                                                        .constraints()
                                                                                        .values()
                                                                                        .stream()
                                                                                        .flatMap(
                                                                                                Set
                                                                                                        ::stream)
                                                                                        .distinct()
                                                                                        .map(
                                                                                                index ->
                                                                                                        queryLink(
                                                                                                                view,
                                                                                                                ordinal,
                                                                                                                name,
                                                                                                                root,
                                                                                                                "PROVEN",
                                                                                                                index))
                                                                                : Stream
                                                                                        .<LineageQueryRecordDO>
                                                                                                empty();
                                                                return Stream.concat(
                                                                        Stream.of(
                                                                                catalog, node,
                                                                                plan),
                                                                        selected);
                                                            });
                                    var branchRows =
                                            rows.stream()
                                                    .map(
                                                            row -> {
                                                                String target =
                                                                        text(row.get("target"));
                                                                return queryRecord(
                                                                        view,
                                                                        Kind.BUSINESS_BRANCH,
                                                                        ordinal,
                                                                        new LineageQueryRecordScopeDO(
                                                                                null,
                                                                                target,
                                                                                text(
                                                                                        graph.node(
                                                                                                        target)
                                                                                                .get(
                                                                                                        "parent_id"))),
                                                                        new LineageQueryRecordSearchDO(
                                                                                name,
                                                                                text(
                                                                                        row.get(
                                                                                                "label_status")),
                                                                                ""),
                                                                        row);
                                                            });
                                    var direct =
                                            relationIndexes.getOrDefault(name, Set.of()).stream()
                                                    .flatMap(
                                                            index ->
                                                                    Stream.of(
                                                                            queryLink(
                                                                                    view, ordinal,
                                                                                    name, "",
                                                                                    "DIRECT",
                                                                                    index),
                                                                            queryLink(
                                                                                    view,
                                                                                    ordinal,
                                                                                    name,
                                                                                    text(
                                                                                            graph.relationRecords()
                                                                                                    .get(
                                                                                                            index)
                                                                                                    .get(
                                                                                                            "target")),
                                                                                    "DIRECT",
                                                                                    index)));
                                    return Stream.concat(
                                            Stream.concat(summaries, branchRows), direct);
                                });
        var diagnostic =
                resolutions.entrySet().stream()
                        .flatMap(
                                entry -> {
                                    var definition = graph.definitionRecords().get(entry.getKey());
                                    String target = text(definition.get("target"));
                                    return entry.getValue().entrySet().stream()
                                            .filter(
                                                    item ->
                                                            !text(item.getValue().get("kind"))
                                                                            .equals("blank")
                                                                    || !((List<?>)
                                                                                    item.getValue()
                                                                                            .get(
                                                                                                    "labels"))
                                                                            .isEmpty()
                                                                    || !((List<?>)
                                                                                    item.getValue()
                                                                                            .get(
                                                                                                    "issues"))
                                                                            .isEmpty())
                                            .map(
                                                    item -> {
                                                        Map<String, Object> row =
                                                                new LinkedHashMap<>(
                                                                        item.getValue());
                                                        row.put(
                                                                "document",
                                                                definition.get("document"));
                                                        row.put("target", target);
                                                        row.put("path", item.getKey());
                                                        var record =
                                                                queryRecord(
                                                                        view,
                                                                        Kind.BUSINESS_DIAGNOSTIC,
                                                                        ordinal,
                                                                        new LineageQueryRecordScopeDO(
                                                                                null,
                                                                                target,
                                                                                text(
                                                                                        graph.node(
                                                                                                        target)
                                                                                                .get(
                                                                                                        "parent_id"))),
                                                                        new LineageQueryRecordSearchDO(
                                                                                "",
                                                                                text(
                                                                                        row.get(
                                                                                                "status")),
                                                                                ""),
                                                                        row);
                                                        return new LineageQueryRecordDO(
                                                                LineageGraph.stableQueryRecordId(
                                                                        view,
                                                                        Kind.BUSINESS_DIAGNOSTIC,
                                                                        definition.get("id"),
                                                                        item.getKey()),
                                                                record.view(),
                                                                record.kind(),
                                                                record.ordinal(),
                                                                record.source(),
                                                                record.target(),
                                                                record.sourceParent(),
                                                                record.targetParent(),
                                                                record.code(),
                                                                record.severity(),
                                                                record.searchText(),
                                                                record.detail());
                                                    });
                                });
        return Stream.concat(labels, diagnostic);
    }

    private LineageQueryRecordDO queryLink(
            String view, AtomicLong ordinal, String tag, String root, String mode, int index) {
        String evidenceId =
                LineageGraph.stableQueryRecordId(
                        view, Kind.EVIDENCE, graph.relationRecords().get(index).get("id"));
        return queryRecord(
                view,
                Kind.BUSINESS_LINK,
                ordinal,
                new LineageQueryRecordScopeDO(root, evidenceId, null),
                new LineageQueryRecordSearchDO(tag, mode, ""),
                Map.of());
    }

    private LineageQueryRecordDO queryRecord(
            String view,
            Kind kind,
            AtomicLong ordinal,
            LineageQueryRecordScopeDO scope,
            LineageQueryRecordSearchDO searchCriteria,
            Map<String, Object> detail) {
        return LineageGraph.queryRecord(
                view,
                kind,
                ordinal.getAndIncrement(),
                new LineageQueryRecordScopeDO(
                        scope.source(), scope.target(), null, scope.targetParent()),
                searchCriteria,
                detail);
    }

    private static final class QuerySummary {
        private final Set<String> fields = new HashSet<>(), tables = new HashSet<>();
        private long branches, withoutSources, candidates, evidence, nodeEvidence;

        private void branch(Map<String, Object> row, String target, String table) {
            fields.add(target);
            tables.add(table);
            branches++;
            if (((Number) row.get("source_count")).longValue() == 0) {
                withoutSources++;
            }
            if (Set.of("candidate", "partial").contains(text(row.get("label_status")))) {
                candidates++;
            }
        }

        private Map<String, Object> summary(String name) {
            return result(
                    "name",
                    name,
                    "table_count",
                    tables.size(),
                    "field_count",
                    fields.size(),
                    "branch_count",
                    branches,
                    "evidence_count",
                    evidence,
                    "branches_without_sources",
                    withoutSources,
                    "candidate_branch_count",
                    candidates);
        }

        private Map<String, Object> nodeInfo(String root) {
            return result(
                    "id",
                    root,
                    "business_match",
                    true,
                    "business_field_count",
                    fields.size(),
                    "business_branch_count",
                    branches,
                    "business_evidence_count",
                    nodeEvidence);
        }
    }

    public Map<String, Object> fieldUpstream(
            String root,
            String name,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges) {
        return fieldLineage(root, name, "upstream", depth, maxNodes, includeConstants, maxEdges);
    }

    public Map<String, Object> fieldLineage(
            String root,
            String name,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges) {
        return fieldLineage(
                root,
                name,
                direction,
                new LineageTraversalDO(depth, maxNodes, includeConstants, maxEdges),
                "proven");
    }

    public Map<String, Object> fieldLineage(
            String root,
            String name,
            String direction,
            LineageTraversalDO traversalOptions,
            String scopeMode) {
        requireScopeMode(scopeMode);
        if (!text(graph.node(root).get("type")).equals("column")) {
            throw new IllegalArgumentException("Select a column before querying business lineage");
        }
        if (!matches(name, root)) {
            throw new IllegalArgumentException(
                    "The selected column has no record for this business label");
        }
        Set<Integer> direct = relationIndexes(name, root);
        Scope scope;
        if (direction.equals("downstream")) {
            scope = new Scope("not_applicable", "下游按普通字段引用展示", Map.of(), List.of());
        } else {
            if (scopeMode.equals("legacy")) {
                scope = new Scope("legacy", "保留原有跨层上下文", Map.of(), List.of());
            } else {
                scope = provenScope(name, root);
            }
        }
        LineageGraph.EdgePredicate allowed =
                (source, target, traversal) -> {
                    if (traversal.equals("upstream") && scope.constraints().containsKey(target)) {
                        return graph.edgeRelationIndexes("column", source, target).stream()
                                .anyMatch(scope.constraints().get(target)::contains);
                    }
                    return graph.valueEdge(source, target)
                            && (traversal.equals("downstream")
                                    || !target.equals(root)
                                    || graph.edgeRelationIndexes("column", source, target).stream()
                                            .anyMatch(direct::contains));
                };
        Map<String, Object> data =
                graph.subgraph(
                        root,
                        direction,
                        traversalOptions.depth(),
                        traversalOptions.maxNodes(),
                        traversalOptions.includeConstants(),
                        traversalOptions.maxEdges(),
                        allowed);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceNodes = (List<Map<String, Object>>) data.get("nodes");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceEdges = (List<Map<String, Object>>) data.get("edges");
        List<Map<String, Object>> nodes =
                sourceNodes.stream()
                        .map(
                                node -> {
                                    Map<String, Object> item = new LinkedHashMap<>(node);
                                    item.put("business_match", text(node.get("id")).equals(root));
                                    return item;
                                })
                        .toList();
        List<Map<String, Object>> edges =
                sourceEdges.stream()
                        .map(
                                edge -> {
                                    int count =
                                            text(edge.get("target")).equals(root)
                                                    ? (int)
                                                            graph
                                                                    .edgeRelationIndexes(
                                                                            "column",
                                                                            text(
                                                                                    edge.get(
                                                                                            "source")),
                                                                            root)
                                                                    .stream()
                                                                    .filter(direct::contains)
                                                                    .count()
                                                    : 0;
                                    Map<String, Object> item = new LinkedHashMap<>(edge);
                                    int pathCount = 0;
                                    String target = text(edge.get("target"));
                                    boolean scoped = scope.constraints().containsKey(target);
                                    if (scoped) {
                                        int selectedCount =
                                                (int)
                                                        graph
                                                                .edgeRelationIndexes(
                                                                        "column",
                                                                        text(edge.get("source")),
                                                                        target)
                                                                .stream()
                                                                .filter(
                                                                        scope.constraints()
                                                                                        .get(target)
                                                                                ::contains)
                                                                .count();
                                        item.put("evidence_count", selectedCount);
                                        if (target.equals(root)) {
                                            count = selectedCount;
                                        } else {
                                            pathCount = selectedCount;
                                        }
                                    }
                                    item.putAll(
                                            result(
                                                    "business_match_count",
                                                    count,
                                                    "business_direct_count",
                                                    count,
                                                    "business_inherited_count",
                                                    0,
                                                    "business_path_count",
                                                    pathCount,
                                                    "business_evidence_scoped",
                                                    scoped));
                                    return item;
                                })
                        .toList();
        Map<String, Object> result = new LinkedHashMap<>(data);
        result.put("nodes", nodes);
        result.put("edges", edges);
        result.put("business_tag", name);
        result.put(
                "business_scope",
                direction.equals("upstream")
                        ? "selected_field_business_upstream"
                        : "selected_field_business_lineage");
        result.put("business_summary", summary(name, root));
        result.put(
                "deeper_upstream_scope",
                scope.constraints().isEmpty()
                        ? "complete_lineage_of_selected_sources"
                        : "proven_source_branches_then_context");
        result.put(
                "business_filter",
                result(
                        "mode",
                        scopeMode,
                        "status",
                        scope.status(),
                        "reason",
                        scope.reason(),
                        "constrained_targets",
                        scope.constraints().keySet().stream().sorted().toList(),
                        "proofs",
                        scope.proofs(),
                        "max_proven_hops",
                        scope.constraints().isEmpty() ? 0 : 2));
        result.put("downstream_scope", "all_field_references_unfiltered");
        result.put("business_propagated", false);
        boolean candidate =
                records(name, root).stream()
                        .anyMatch(
                                branch ->
                                        Set.of("candidate", "partial")
                                                .contains(text(branch.get("label_status"))));
        result.put("candidate_business", candidate);
        result.put("business_certainty", candidate ? "candidate" : "resolved");
        return result;
    }

    public static String businessName(Object value, String line) {
        if (!(value instanceof String)) {
            return "";
        }
        String text = ((String) value).trim();
        Matcher alias =
                Pattern.compile(
                                "(?is)^(['\"])(.*)\\1\\s+(?:AS\\s+)?(?:YWGSBM|YSGSBM|BIZ_LABEL|BIZ_LABEL_DESC|YWBQ)$")
                        .matcher(text);
        if (alias.matches()) {
            text = alias.group(2).replace(alias.group(1) + alias.group(1), alias.group(1)).trim();
        } else if (text.length() >= 2
                && (text.charAt(0) == '\'' || text.charAt(0) == '"')
                && text.charAt(text.length() - 1) == text.charAt(0)) {
            text = text.substring(1, text.length() - 1).trim();
        }
        if (text.isBlank()
                || text.equalsIgnoreCase("null")
                || text.matches("(?is)^CONST:\\s*(?:['\"]?\\s*(?:NULL)?\\s*['\"]?)?$")) {
            return "";
        }
        String last = lastIdentifier(text);
        if (BUSINESS_FIELDS.contains(last)
                && text.matches(
                        "(?i)^[\"A-Z_][\\w$\"]*(?:\\s*\\.\\s*[\"A-Z_][\\w$\"]*)*(?:\\s+(?:AS\\s+)?[A-Z_][\\w$]*)?$")) {
            return "";
        }
        if (text(line).equalsIgnoreCase("east")) {
            return text;
        }
        if (text.length() > 200
                || RULE.matcher(text).find()
                || text.startsWith("$")
                || text.startsWith(":")
                || text.matches("[A-Za-z_][\\w$]*(?:\\.[A-Za-z_][\\w$]*)+")) {
            return "";
        }
        return text;
    }

    private void registerBranches(int definitionIndex, Map<String, Map<String, Object>> resolved) {
        Map<String, Object> definition = graph.definitionRecords().get(definitionIndex);
        @SuppressWarnings("unchecked")
        List<LineageSource> sources = (List<LineageSource>) definition.get("sources");
        Map<String, Long> sourceCounts = new HashMap<>();
        sources.forEach(source -> sourceCounts.merge(source.path(), 1L, Long::sum));
        String target = text(definition.get("target"));
        String table = text(graph.node(target).get("parent_id"));
        resolved.forEach(
                (path, detail) -> {
                    if (!acceptedStatus(text(detail.get("status")))) {
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> labels =
                            (List<Map<String, Object>>) detail.get("labels");
                    labels.stream()
                            .map(label -> text(label.get("name")))
                            .filter(name -> !name.isBlank())
                            .distinct()
                            .forEach(
                                    name -> {
                                        targets.computeIfAbsent(name, key -> new LinkedHashSet<>())
                                                .add(target);
                                        tableTargets
                                                .computeIfAbsent(name, key -> new TreeMap<>())
                                                .computeIfAbsent(
                                                        table, key -> new LinkedHashSet<>())
                                                .add(target);
                                        Map<String, Object> branch =
                                                result(
                                                        "document",
                                                        definition.get("document"),
                                                        "derivation_index",
                                                        definition.get("index"),
                                                        "target",
                                                        target,
                                                        "path",
                                                        path,
                                                        "raw_label",
                                                        detail.get("raw_value"),
                                                        "source_count",
                                                        sourceCounts.getOrDefault(path, 0L),
                                                        "effective_label",
                                                        name,
                                                        "business_line",
                                                        definition.get("business_line"),
                                                        "original_target",
                                                        target,
                                                        "label_method",
                                                        detail.get("method"),
                                                        "label_status",
                                                        detail.get("status"),
                                                        "label_values",
                                                        labels,
                                                        "label_issues",
                                                        detail.get("issues"));
                                        if (!text(detail.get("source_path")).isEmpty()) {
                                            branch.put("business_tag_inherited", true);
                                            branch.put(
                                                    "business_tag_source_path",
                                                    detail.get("source_path"));
                                        }
                                        branches.computeIfAbsent(name, key -> new ArrayList<>())
                                                .add(branch);
                                    });
                });
    }

    private Map<String, Map<String, Object>> resolveDefinition(
            int definitionIndex, BusinessLabelResolver resolver) {
        Map<String, Object> definition = graph.definitionRecords().get(definitionIndex);
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> logic =
                (Map<String, Map<String, Object>>) definition.get("transform_logic");
        @SuppressWarnings("unchecked")
        List<LineageSource> sources =
                (List<LineageSource>)
                        definition.getOrDefault("original_sources", definition.get("sources"));
        Set<String> paths = new LinkedHashSet<>(logic.keySet());
        sources.forEach(source -> paths.add(source.path()));
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        Map<String, List<String>> groupInputs = new LinkedHashMap<>();
        for (String path : paths.stream().sorted().toList()) {
            Map<String, Object> pathLogic = logic.getOrDefault(path, Map.of());
            LabelValue raw = rawLabel(pathLogic);
            // 标签字段被引用时才解析其值；仅给该字段赋常量，
            // 不能证明字段自身具有业务归属，例如 TECH_LABEL = '001' 或 'STD_*'。
            String kind = classify(raw.value);
            List<Map<String, Object>> labels = new ArrayList<>();
            List<String> issues = new ArrayList<>();
            String status = "unresolved";
            String method = "direct";
            Map<String, Object> context = Map.of();
            if (kind.equals("literal")) {
                String normalized = text(raw.value).trim().replaceFirst("(?i)^CONST:\\s*", "");
                String name = businessName(normalized, text(definition.get("business_line")));
                if (normalized.startsWith("'") || normalized.startsWith("\"")) {
                    Map<String, Object> literal =
                            graph.valueLineageDecider()
                                    .businessValuePlan(
                                            pathLogic,
                                            text(raw.value),
                                            sources.stream()
                                                    .filter(source -> source.path().equals(path))
                                                    .toList());
                    if (literal.get("op").equals("literal")) {
                        name = text(literal.get("value")).trim();
                        if (name.equalsIgnoreCase("null")) {
                            name = "";
                        }
                        if (name.isEmpty()) {
                            kind = "empty";
                            status = "empty";
                        }
                    }
                }
                if (!name.isEmpty()) {
                    labels.add(label(name));
                    status =
                            raw.key.equals("BIZ_LABEL") && name.matches("(?i)STD_[A-Z0-9_]+")
                                    ? "technical"
                                    : "resolved";
                }
                if (text(pathLogic.get("expression")).matches("(?is).*\\bCOALESCE\\s*\\(.*")) {
                    Map<String, Object> plan =
                            graph.valueLineageDecider()
                                    .businessValuePlan(
                                            pathLogic,
                                            text(pathLogic.get("expression")),
                                            sources.stream()
                                                    .filter(source -> source.path().equals(path))
                                                    .toList());
                    @SuppressWarnings("unchecked")
                    List<String> inputs =
                            (List<String>) plan.getOrDefault("group_inputs", List.of());
                    if (!inputs.isEmpty()
                            && inputs.stream()
                                    .allMatch(
                                            ref ->
                                                    ref.endsWith(
                                                            "::"
                                                                    + lastIdentifier(
                                                                            text(
                                                                                    definition.get(
                                                                                            "target")))))) {
                        groupInputs.put(path, inputs);
                    }
                }
            } else if (kind.equals("reference") || kind.equals("rule")) {
                context =
                        resolver.resolve(
                                pathLogic,
                                text(raw.value),
                                sources.stream()
                                        .filter(source -> source.path().equals(path))
                                        .toList(),
                                text(definition.getOrDefault(
                                                "original_target", definition.get("target")))
                                        .replaceFirst("(?i)^column:", ""));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> candidates =
                        (List<Map<String, Object>>) context.get("labels");
                labels.addAll(candidates);
                @SuppressWarnings("unchecked")
                List<String> problems = (List<String>) context.get("issues");
                issues.addAll(problems);
                if (!labels.isEmpty()) {
                    status = issues.isEmpty() ? "candidate" : "partial";
                }
                method = kind;
            } else if (kind.equals("empty")) {
                status = "empty";
            }
            Map<String, Object> row =
                    result(
                            "raw_key",
                            raw.key,
                            "raw_value",
                            raw.value,
                            "kind",
                            kind,
                            "method",
                            method,
                            "source_path",
                            "",
                            "status",
                            status,
                            "labels",
                            labels,
                            "issues",
                            issues,
                            "source_count",
                            sources.stream().filter(source -> source.path().equals(path)).count());
            if (!context.isEmpty()) {
                row.put("driver_table", context.get("driver_table"));
                row.put("filter_condition", context.get("filter_condition"));
            }
            result.put(path, row);
        }
        for (String path : paths) {
            Map<String, Object> row = result.get(path);
            if (!text(row.get("kind")).equals("blank")) {
                continue;
            }
            String parent = path;
            while (parent.contains("-")) {
                parent = parent.substring(0, parent.lastIndexOf('-'));
                Map<String, Object> ancestor = result.get(parent);
                if (ancestor == null || text(ancestor.get("kind")).equals("blank")) {
                    continue;
                }
                if (Set.of("resolved", "technical").contains(text(ancestor.get("status")))) {
                    row.put("labels", ancestor.get("labels"));
                    row.put("status", ancestor.get("status"));
                    row.put("method", "ancestor");
                    row.put("source_path", parent);
                }
                break;
            }
        }
        for (String path : paths) {
            Map<String, Object> row = result.get(path);
            if (!row.get("kind").equals("blank") || !((List<?>) row.get("labels")).isEmpty()) {
                continue;
            }
            String group = path.split("-", 2)[0];
            Set<String> names = new LinkedHashSet<>();
            for (Map.Entry<String, Map<String, Object>> sibling : result.entrySet()) {
                if (sibling.getKey().split("-", 2)[0].equals(group)
                        && sibling.getValue().get("kind").equals("literal")) {
                    for (Object value : (List<?>) sibling.getValue().get("labels")) {
                        names.add(text(((Map<?, ?>) value).get("name")));
                    }
                }
            }
            if (names.size() != 1) {
                continue;
            }
            Set<String> physicalSources = new LinkedHashSet<>();
            for (String source :
                    text(logic.getOrDefault(path, Map.of()).get("source")).split("[;,]")) {
                if (source.trim().matches("[\\w$]+\\.[\\w$]+")) {
                    physicalSources.add(source.trim().toUpperCase(Locale.ROOT));
                }
            }
            if (physicalSources.size() != 1) {
                continue;
            }
            List<String> anchors = new ArrayList<>();
            for (Map.Entry<String, List<String>> anchor : groupInputs.entrySet()) {
                if (anchor.getKey().split("-", 2)[0].equals(group)
                        && result.get(anchor.getKey()).get("status").equals("resolved")
                        && anchor.getValue().stream()
                                .map(ref -> ref.split("::", 2)[0])
                                .toList()
                                .containsAll(physicalSources)) {
                    anchors.add(anchor.getKey());
                }
            }
            if (anchors.size() == 1) {
                String anchor = anchors.get(0);
                row.put("labels", result.get(anchor).get("labels"));
                row.put("status", "resolved");
                row.put("method", "branch_group");
                row.put("source_path", anchor);
                row.put("basis", "COALESCE 取值引用与临时表定义对应：" + physicalSources.iterator().next());
            }
        }
        for (Map<String, Object> row : result.values()) {
            if (!((List<?>) row.get("labels")).isEmpty()
                    && ((Number) row.get("source_count")).longValue() == 0) {
                @SuppressWarnings("unchecked")
                List<String> issues = (List<String>) row.get("issues");
                issues.add("有标签加工说明，sources 未登记该路径的来源；未补造血缘连线");
            }
        }
        return result;
    }

    private LabelValue rawLabel(Map<String, Object> logic) {
        for (String key : List.of("YWGSBM", "YSGSBM", "BIZ_LABEL")) {
            for (Map.Entry<String, Object> entry : logic.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key)
                        && entry.getValue() != null
                        && (!(entry.getValue() instanceof String value) || !value.isBlank())) {
                    return new LabelValue(key, entry.getValue());
                }
            }
        }
        return new LabelValue("", null);
    }

    private String classify(Object value) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return "blank";
        }
        if (!(value instanceof String)) {
            return "unknown";
        }
        String text = ((String) value).trim();
        if (text.toUpperCase(Locale.ROOT).startsWith("CONST:")) {
            text = text.substring(6).trim();
        }
        text = text.replaceFirst("(?i)\\s+(?:AS\\s+)?(?:YWGSBM|YSGSBM|BIZ_LABEL|YWBQ)$", "");
        if (text.length() >= 2
                && (text.charAt(0) == '\'' || text.charAt(0) == '"')
                && text.charAt(text.length() - 1) == text.charAt(0)) {
            text = text.substring(1, text.length() - 1).trim();
        }
        if (text.isEmpty() || text.equalsIgnoreCase("null")) {
            return "empty";
        }
        if (BUSINESS_REFERENCE.matcher(text).matches()
                || text.matches(SQL_IDENTIFIER + "(?:\\s*\\.\\s*" + SQL_IDENTIFIER + ")+")) {
            return "reference";
        }
        if (RULE.matcher(text).find() || text.startsWith("$") || text.startsWith(":")) {
            return "rule";
        }
        return "literal";
    }

    private int definitionIndex(Map<String, Object> relation) {
        return definitionPositions.get(text(relation.get("derivation_id")));
    }

    private void requireScopeMode(String mode) {
        if (!Set.of("proven", "legacy").contains(mode)) {
            throw new IllegalArgumentException("scope_mode must be proven or legacy");
        }
    }

    private Scope provenScope(String name, String root) {
        return provenScopes.computeIfAbsent(List.of(root, name), key -> proveScope(name, root));
    }

    @SuppressWarnings("unchecked")
    private Scope proveScope(String name, String root) {
        if (graph.mappingMerged(root)) {
            return fallback("映射节点包含多个原始字段，暂未跨层筛选");
        }
        LineageGraph original = graph.originalGraph();
        BusinessIndex raw = original.business();
        String originalRoot = graph.originalNodeId(root);
        List<Integer> roots =
                raw.definitionsByTarget.getOrDefault(
                        originalRoot.toUpperCase(Locale.ROOT), List.of());
        if (roots.size() != 1) {
            return fallback("当前字段存在多份定义，暂未跨层筛选");
        }
        if (BUSINESS_FIELDS.contains(lastIdentifier(originalRoot))) {
            return fallback("标签字段本身暂未跨层筛选");
        }
        int rootIndex = roots.get(0);
        Map<String, Object> record = original.definitionRecords().get(rootIndex);
        List<LineageSource> sources = (List<LineageSource>) record.get("sources");
        if (sources.size() != 1 || sources.get(0).kind() != SourceKind.COLUMN) {
            return fallback("当前字段不是单一来源透传，暂未跨层筛选");
        }
        LineageSource source = sources.get(0);
        Map<String, Map<String, Object>> logic =
                (Map<String, Map<String, Object>>) record.get("transform_logic");
        Map<String, Object> pathLogic = logic.getOrDefault(source.path(), Map.of());
        String labelRef =
                graph.valueLineageDecider()
                        .businessReference(pathLogic, text(rawLabel(pathLogic).value));
        if (labelRef.isBlank()) {
            return fallback("缺少值与标签同路透传证据，暂未跨层筛选");
        }
        labelRef = ScopedReference.inScopeOf(source.ref(), labelRef);
        if (!source.ref().split("::", 2)[0].equals(labelRef.split("::", 2)[0])) {
            return fallback("取值与标签引用不同来源表，暂未跨层筛选");
        }
        Map<String, Object> resolution =
                raw.resolutions.get(rootIndex).getOrDefault(source.path(), Map.of());
        Set<String> tags = labelNames(resolution);
        if (!Set.of("candidate", "resolved").contains(text(resolution.get("status")))
                || !((List<?>) resolution.getOrDefault("issues", List.of())).isEmpty()
                || !tags.contains(name)) {
            return fallback("标签解析证据不完整，暂未跨层筛选");
        }
        String middleId = "column:" + source.ref();
        List<Integer> middles =
                raw.definitionsByTarget.getOrDefault(middleId.toUpperCase(Locale.ROOT), List.of());
        List<Integer> labels =
                raw.definitionsByTarget.getOrDefault(
                        "COLUMN:" + labelRef.toUpperCase(Locale.ROOT), List.of());
        if (middles.size() != 1 || labels.size() != 1) {
            return fallback("上游取值或标签定义缺失、多份，暂未跨层筛选");
        }
        int middleIndex = middles.get(0);
        Map<String, Object> middle = original.definitionRecords().get(middleIndex);
        Map<String, Object> label = original.definitionRecords().get(labels.get(0));
        if (!middle.get("document").equals(label.get("document"))) {
            return fallback("取值与标签定义不在同一文档，暂未跨层筛选");
        }
        Set<String> paths = new LinkedHashSet<>();
        ((List<LineageSource>) middle.get("sources")).forEach(item -> paths.add(item.path()));
        Map<String, Map<String, Object>> labelLogic =
                (Map<String, Map<String, Object>>) label.get("transform_logic");
        Map<String, String> pathTags = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry :
                raw.resolutions.get(middleIndex).entrySet()) {
            String path = entry.getKey();
            Map<String, Object> row = entry.getValue();
            Set<String> names = labelNames(row);
            if (!paths.contains(path) && names.isEmpty()) {
                continue;
            }
            String literal =
                    graph.valueLineageDecider()
                            .businessLiteral(
                                    text(
                                            labelLogic
                                                    .getOrDefault(path, Map.of())
                                                    .get("expression")));
            if (!paths.contains(path)
                    || !text(row.get("status")).equals("resolved")
                    || !((List<?>) row.get("issues")).isEmpty()
                    || names.size() != 1
                    || !names.contains(literal)) {
                return fallback("上游业务分支与取值路径未完整对应，暂未跨层筛选");
            }
            pathTags.put(path, literal);
        }
        if (!pathTags.keySet().equals(paths)
                || !new HashSet<>(pathTags.values()).containsAll(tags)) {
            return fallback("上游业务分支与取值路径未完整对应，暂未跨层筛选");
        }
        if (!graph.valueLineageDecider()
                .provesBusinessPassthrough(pathLogic, source.ref(), labelRef)) {
            return fallback("SQL尚不能证明值与标签来自同一行，暂未跨层筛选");
        }
        Set<String> selectedPaths = new LinkedHashSet<>();
        pathTags.forEach(
                (path, tag) -> {
                    if (tag.equals(name)) {
                        selectedPaths.add(path);
                    }
                });
        Set<Integer> selected = new LinkedHashSet<>();
        for (int index : raw.definitionRelations.getOrDefault(middleIndex, List.of())) {
            if (selectedPaths.contains(text(original.relationRecords().get(index).get("path")))
                    && graph.relationSuppliesValue(index)) {
                selected.add(index);
            }
        }
        if (selected.isEmpty()) {
            return fallback("所选分支暂无可展示的取值关系，保留原有来源");
        }
        String projectedMiddle = graph.projectNodeId(middleId);
        Set<String> involved = new LinkedHashSet<>(List.of(root, projectedMiddle));
        selected.forEach(
                index -> involved.add(text(graph.relationRecords().get(index).get("source"))));
        if (involved.stream().anyMatch(graph::mappingMerged)) {
            return fallback("映射节点包含多个原始字段，暂未跨层筛选");
        }
        if (Boolean.TRUE.equals(graph.node(root).get("cyclic"))
                || Boolean.TRUE.equals(graph.node(projectedMiddle).get("cyclic"))) {
            return fallback("当前透传链路存在循环，暂未跨层筛选");
        }
        Set<Integer> direct = new LinkedHashSet<>();
        raw.definitionRelations.getOrDefault(rootIndex, List.of()).stream()
                .filter(graph::relationSuppliesValue)
                .forEach(direct::add);
        if (direct.isEmpty()) {
            return fallback("当前字段暂无可展示的取值关系，保留原有来源");
        }
        return new Scope(
                "applied",
                "同一来源别名的值与标签透传，上游分支逐路径对应",
                Map.of(root, Set.copyOf(direct), projectedMiddle, Set.copyOf(selected)),
                List.of(
                        result(
                                "root",
                                root,
                                "middle",
                                projectedMiddle,
                                "original_middle",
                                middleId,
                                "document",
                                record.get("document"),
                                "derivation_index",
                                record.get("index"),
                                "path",
                                source.path(),
                                "upstream_document",
                                middle.get("document"),
                                "upstream_derivation_index",
                                middle.get("index"),
                                "selected_paths",
                                selectedPaths.stream().sorted().toList(),
                                "label_field",
                                labelRef)));
    }

    @SuppressWarnings("unchecked")
    private Set<String> labelNames(Map<String, Object> resolution) {
        Set<String> names = new LinkedHashSet<>();
        ((List<Map<String, Object>>) resolution.getOrDefault("labels", List.of()))
                .forEach(row -> names.add(text(row.get("name"))));
        return names;
    }

    private Scope fallback(String reason) {
        return new Scope("fallback", reason, Map.of(), List.of());
    }

    private record Scope(
            String status,
            String reason,
            Map<String, Set<Integer>> constraints,
            List<Map<String, Object>> proofs)
            implements java.io.Serializable {
        private Scope {
            constraints = Map.copyOf(constraints);
            proofs = proofs.stream().map(Map::copyOf).toList();
        }
    }

    private boolean acceptedStatus(String status) {
        return Set.of("resolved", "candidate", "partial").contains(status);
    }

    private static String lastIdentifier(String value) {
        Matcher matcher = QUALIFIED_REFERENCE.matcher(text(value).trim());
        String last = "";
        while (matcher.find()) {
            last = matcher.group(1).replace("\"", "").toUpperCase(Locale.ROOT);
        }
        return last;
    }

    private static Map<String, Object> label(String name) {
        return result("name", name, "conditions", List.of(), "evidence", List.of());
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private static final class LabelValue {
        private final String key;
        private final Object value;

        private LabelValue(String key, Object value) {
            this.key = key;
            this.value = value;
        }
    }
}
