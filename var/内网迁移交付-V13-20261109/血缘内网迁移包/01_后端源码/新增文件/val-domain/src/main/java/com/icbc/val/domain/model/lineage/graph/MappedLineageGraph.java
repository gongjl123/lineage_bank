package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordScopeDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordSearchDO;

import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 原始图的只读业务表投影；技术标识和加工依据仍可通过别名及
 * original_* 字段追溯，展示归并不丢失原始身份。
 */
public final class MappedLineageGraph {

    private static final String TABLE_PREFIX = "table:";
    private static final String COLUMN_PREFIX = "column:";

    private final LineageGraph original;
    private final LineageGraph graph;
    private final TableNameMapper mapper;
    private final NameDictionary dictionary;
    private final com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog metadata;
    private final Map<String, String> aliases;
    private final Map<String, Map<String, Object>> nodeMetadata;
    private final List<Map<String, Object>> pendingFields;
    private final Map<String, Long> pendingFieldCounts;
    private final Map<String, Object> mappingSummary;
    private final List<LineageIssue> issues;
    private final Map<String, List<String>> searchText;

    public MappedLineageGraph(
            LineageGraph original, TableNameMapper mapper, NameDictionary dictionary) {
        this(
                original,
                mapper,
                dictionary,
                com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog.disabled());
    }

    public MappedLineageGraph(
            LineageGraph original,
            TableNameMapper mapper,
            NameDictionary dictionary,
            com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog metadata) {
        this(original, mapper, dictionary, metadata, ProjectionPlan.build(original, mapper));
    }

    /** 仅展示名变化时复用已有的不可变投影和 SQL 分析结果。 */
    public MappedLineageGraph withDictionary(NameDictionary names) {
        return withMetadata(names, metadata);
    }

    public MappedLineageGraph withMetadata(
            NameDictionary names,
            com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog metadata) {
        return new MappedLineageGraph(this, names, metadata);
    }

    private MappedLineageGraph(
            MappedLineageGraph previous,
            NameDictionary names,
            com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog metadata) {
        this.original = previous.original;
        this.graph = previous.graph;
        this.mapper = previous.mapper;
        this.dictionary = names;
        this.metadata = metadata;
        this.aliases = previous.aliases;
        this.nodeMetadata = previous.nodeMetadata;
        this.pendingFields = previous.pendingFields;
        this.pendingFieldCounts = previous.pendingFieldCounts;
        this.mappingSummary = previous.mappingSummary;
        this.issues = previous.issues;
        this.searchText = buildSearchText();
    }

    private MappedLineageGraph(
            LineageGraph original,
            TableNameMapper mapper,
            NameDictionary dictionary,
            com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog metadata,
            ProjectionPlan plan) {
        this.original = original;
        this.mapper = mapper;
        this.dictionary = dictionary;
        this.metadata = metadata;
        this.aliases = java.util.Map.copyOf(plan.aliases);
        this.pendingFields =
                plan.pendingFields.stream()
                        .map(LinkedHashMap::new)
                        .<Map<String, Object>>map(Map::copyOf)
                        .toList();
        Map<String, Long> pendingCounts = new java.util.LinkedHashMap<>();
        for (Map<String, Object> pending : pendingFields) {
            pendingCounts.merge(text(pending.get("business_table")), 1L, Long::sum);
        }
        this.pendingFieldCounts = java.util.Map.copyOf(pendingCounts);
        this.graph =
                new LineageGraph(
                        original.sourceDocuments(),
                        original.initialIssues(),
                        original.valueLineageDecider(),
                        plan.projector(),
                        original);
        this.nodeMetadata = buildNodeMetadata(plan);
        this.mappingSummary = buildSummary(plan);
        List<LineageIssue> projectedIssues = new java.util.ArrayList<>(graph.issues());
        for (Map<String, Object> pending : pendingFields) {
            projectedIssues.add(
                    LineageIssue.of(
                                    "MAPPING_FIELD_PENDING",
                                    text(pending.get("message")),
                                    null,
                                    text(pending.get("node_id")),
                                    LineageIssue.Severity.INFO)
                            .with("source", pending.get("source"))
                            .with("target", pending.get("target"))
                            .with("reason", pending.get("reason")));
        }
        this.issues = java.util.List.copyOf(projectedIssues);
        this.searchText = buildSearchText();
    }

    public String resolve(String nodeId) {
        String resolved = aliases.getOrDefault(nodeId, nodeId);
        return graph.resolve(resolved);
    }

    public Map<String, Object> node(String nodeId) {
        String resolved = resolve(nodeId);
        Map<String, Object> result = new LinkedHashMap<>(graph.node(resolved));
        result.putAll(nodeMetadata.getOrDefault(resolved, Map.of()));
        if (!"constant".equals(result.get("type"))) {
            String parent =
                    "table".equals(result.get("type")) ? resolved : text(result.get("parent_id"));
            String internalTable =
                    parent.startsWith(TABLE_PREFIX) ? parent.substring(TABLE_PREFIX.length()) : "";
            String displayTable = ScopedReference.plain(internalTable);
            result.put(
                    "original_table",
                    text(result.get("original_qualified_name")).split("::", 2)[0]);
            result.put("display_table", displayTable);
            result.put(
                    "display_qualified_name",
                    "column".equals(result.get("type"))
                            ? displayTable + "::" + result.get("name")
                            : displayTable);
            long pending = pendingFieldCounts.getOrDefault(internalTable, 0L);
            result.put("pending_field_count", "table".equals(result.get("type")) ? pending : 0L);
        }
        result.put("lineage_view", "mapped");
        if (metadata.enabled()) {
            String app =
                    "constant".equals(result.get("type"))
                            ? ""
                            : ScopedReference.application(
                                    resolved.substring(resolved.indexOf(':') + 1));
            if (!app.isBlank()) {
                result.putAll(
                        metadata.lookup(
                                app,
                                Boolean.TRUE.equals(result.get("mapping_pending"))
                                        ? text(result.get("qualified_name"))
                                        : text(result.get("display_qualified_name"))));
            } else {
                result.put("name_status", "not_applicable");
            }
            return result;
        }
        return dictionary.decorate(result);
    }

    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>(graph.stats());
        result.put("lineage_view", "mapped");
        result.put("mapping_connectivity", mappingSummary);
        Map<String, Object> raw = original.stats();
        result.put(
                "original_counts",
                result(
                        "entities",
                        raw.get("entities"),
                        "tables",
                        raw.get("tables"),
                        "columns",
                        raw.get("columns"),
                        "relations",
                        raw.get("relations"),
                        "derivations",
                        raw.get("derivations")));
        return result;
    }

    public Map<String, Object> search(
            LineageNodeFilterDO filter,
            int offset,
            int limit,
            String line,
            Set<String> visibleNodes) {
        String resolvedParent =
                filter.parentId() == null || filter.parentId().isBlank()
                        ? ""
                        : resolve(filter.parentId());
        Set<String> resolvedVisible = null;
        if (visibleNodes != null) {
            resolvedVisible = new LinkedHashSet<>();
            for (String node : visibleNodes) {
                resolvedVisible.add(aliases.getOrDefault(node, node));
            }
        }
        String needle = text(filter.query()).trim().toUpperCase(Locale.ROOT);
        Map<String, Object> base =
                graph.search(
                        new LineageNodeFilterDO(
                                "",
                                filter.kind(),
                                filter.namespace(),
                                filter.status(),
                                resolvedParent),
                        offset,
                        limit,
                        line,
                        resolvedVisible,
                        id -> needle.isEmpty() || matches(id, needle));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> baseItems = (List<Map<String, Object>>) base.get("items");
        return result(
                "total",
                base.get("total"),
                "offset",
                offset,
                "items",
                baseItems.stream().map(item -> node(text(item.get("id")))).toList());
    }

    public Map<String, Object> subgraph(
            String root,
            String direction,
            int depth,
            int maxNodes,
            boolean includeConstants,
            int maxEdges,
            LineageGraph.EdgePredicate edgeAllowed) {
        return mappedResult(
                graph.subgraph(
                        resolve(root),
                        direction,
                        depth,
                        maxNodes,
                        includeConstants,
                        maxEdges,
                        edgeAllowed));
    }

    public Map<String, Object> impact(String root, int depth, int maxNodes) {
        return mappedResult(graph.impact(resolve(root), depth, maxNodes));
    }

    public Map<String, Object> associatedTables(String root, int maxNodes) {
        return mappedResult(graph.associatedTables(resolve(root), maxNodes));
    }

    public Map<String, Object> tablePath(
            String root, String target, String direction, int maxNodes) {
        return mappedResult(graph.tablePath(resolve(root), resolve(target), direction, maxNodes));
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
        Map<String, Object> result =
                new LinkedHashMap<>(
                        graph.evidence(
                                resolve(root),
                                optionalResolve(source),
                                optionalResolve(target),
                                offset,
                                limit,
                                query,
                                allowedRelations));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceItems = (List<Map<String, Object>>) result.get("items");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> sourceItem : sourceItems) {
            Map<String, Object> item = new LinkedHashMap<>(sourceItem);
            item.put(
                    "mapping_basis",
                    mappingBasis(
                            text(item.get("original_source")), text(item.get("original_target"))));
            item.put("source_mapping_pending", isPending(text(item.get("source"))));
            item.put("target_mapping_pending", isPending(text(item.get("target"))));
            items.add(item);
        }
        result.put("items", items);
        result.put("lineage_view", "mapped");
        return metadata.decorateResult(result);
    }

    public Map<String, Object> definitions(String root, int offset, int limit, String query) {
        Map<String, Object> result =
                new LinkedHashMap<>(graph.definitions(resolve(root), offset, limit, query));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sourceItems = (List<Map<String, Object>>) result.get("items");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> sourceItem : sourceItems) {
            Map<String, Object> item = new LinkedHashMap<>(sourceItem);
            item.put("mapping_basis", mappingBasis(text(item.get("original_target"))));
            items.add(item);
        }
        result.put("items", items);
        result.put("lineage_view", "mapped");
        return metadata.decorateResult(result);
    }

    public Map<String, Object> mappingStatus(
            String query, int offset, int limit, Set<String> allowedNodes) {
        String needle = text(query).trim().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> rows =
                pendingFields.stream()
                        .filter(
                                item ->
                                        allowedNodes == null
                                                || allowedNodes.contains(item.get("node_id")))
                        .filter(
                                item ->
                                        needle.isEmpty()
                                                || text(item.get("source")).contains(needle)
                                                || text(item.get("target")).contains(needle))
                        .sorted(
                                Comparator.comparing(
                                        item ->
                                                text(item.get("target"))
                                                        + "\0"
                                                        + text(item.get("source"))))
                        .toList();
        return result(
                "summary",
                allowedNodes == null ? mappingSummary : Map.of(),
                "total",
                rows.size(),
                "offset",
                offset,
                "items",
                rows.stream().skip(Math.max(0, offset)).limit(Math.max(0, limit)).toList());
    }

    public Map<String, Object> mappingSummary() {
        return mappingSummary;
    }

    public List<LineageIssue> issues() {
        return issues;
    }

    public BusinessIndex business() {
        return graph.business();
    }

    public LineageGraph projectedGraph() {
        return graph;
    }

    /** 在发布阶段生成投影；记录包含全局判定语义，不使用局部查询结果近似代替。 */
    public java.util.stream.Stream<Map<String, Object>> streamQueryNodes() {
        return graph.streamEntityRecordsForStorage()
                .map(
                        raw -> {
                            String id = text(raw.get("id"));
                            Map<String, Object> row = node(id);
                            return result(
                                    "id",
                                    id,
                                    "type",
                                    row.get("type"),
                                    "parent_id",
                                    row.get("parent_id"),
                                    "sort_key",
                                    "constant".equals(row.get("type"))
                                            ? row.get("qualified_name")
                                            : id.substring(id.indexOf(':') + 1),
                                    "search_terms",
                                    searchText.get(id),
                                    "detail",
                                    row);
                        });
    }

    public java.util.stream.Stream<Map.Entry<String, String>> streamQueryAliases() {
        return aliases.entrySet().stream();
    }

    public java.util.stream.Stream<Map<String, Object>> streamQueryEdges() {
        return graph.streamQueryEdges()
                .map(
                        row -> {
                            List<Integer> indexes =
                                    graph.edgeRelationIndexes(
                                            text(row.get("level")),
                                            text(row.get("source")),
                                            text(row.get("target")));
                            long changed = 0;
                            Set<String> lines = new TreeSet<>();
                            for (int index : indexes) {
                                Map<String, Object> relation = graph.relationRecords().get(index);
                                if (Boolean.TRUE.equals(relation.get("mapping_applied"))) {
                                    changed++;
                                }
                                String line = text(relation.get("business_line"));
                                if (!line.isBlank()) {
                                    lines.add(line);
                                }
                            }
                            row.put("mapping_evidence_count", changed);
                            row.put("business_lines", List.copyOf(lines));
                            return row;
                        });
    }

    public java.util.stream.Stream<LineageQueryRecordDO> streamQueryRecords() {
        var rawRows =
                original.streamQueryRecords("raw", original.issues())
                        .map(
                                row ->
                                        row.kind() == LineageRecordQueryDO.Kind.EVIDENCE
                                                        || row.kind()
                                                                == LineageRecordQueryDO.Kind
                                                                        .DEFINITION
                                                ? row.withDetail(
                                                        metadata.decorateResult(row.detail()))
                                                : row);
        var mappedRows =
                graph.streamQueryRecords("mapped", issues)
                        .map(
                                row -> {
                                    Map<String, Object> detail = new LinkedHashMap<>(row.detail());
                                    switch (row.kind()) {
                                        case EVIDENCE -> {
                                            detail.put(
                                                    "mapping_basis",
                                                    mappingBasis(
                                                            text(detail.get("original_source")),
                                                            text(detail.get("original_target"))));
                                            detail.put(
                                                    "source_mapping_pending",
                                                    isPending(text(detail.get("source"))));
                                            detail.put(
                                                    "target_mapping_pending",
                                                    isPending(text(detail.get("target"))));
                                        }
                                        case DEFINITION ->
                                                detail.put(
                                                        "mapping_basis",
                                                        mappingBasis(
                                                                text(
                                                                        detail.get(
                                                                                "original_target"))));
                                        case STATS -> detail = stats();
                                        default -> {}
                                    }
                                    return row.withDetail(
                                            row.kind() == LineageRecordQueryDO.Kind.EVIDENCE
                                                            || row.kind()
                                                                    == LineageRecordQueryDO.Kind
                                                                            .DEFINITION
                                                    ? metadata.decorateResult(detail)
                                                    : detail);
                                });
        var pending =
                java.util.stream.IntStream.range(0, pendingFields.size())
                        .mapToObj(
                                index -> {
                                    Map<String, Object> row = pendingFields.get(index);
                                    return LineageGraph.queryRecord(
                                            "mapped",
                                            LineageRecordQueryDO.Kind.MAPPING_STATUS,
                                            index,
                                            new LineageQueryRecordScopeDO(
                                                    text(row.get("source")),
                                                    text(row.get("target")),
                                                    null,
                                                    null),
                                            new LineageQueryRecordSearchDO("", "", ""),
                                            row);
                                });
        var summary =
                java.util.stream.Stream.of(
                        LineageGraph.queryRecord(
                                "mapped",
                                LineageRecordQueryDO.Kind.MAPPING_SUMMARY,
                                0,
                                new LineageQueryRecordScopeDO(null, null, null, null),
                                new LineageQueryRecordSearchDO("", "", ""),
                                mappingSummary));
        return java.util.stream.Stream.concat(
                java.util.stream.Stream.concat(rawRows, mappedRows),
                java.util.stream.Stream.concat(pending, summary));
    }

    public Map<String, Object> decorateResult(Map<String, Object> source) {
        return mappedResult(source);
    }

    private Map<String, Object> mappedResult(Map<String, Object> source) {
        Map<String, Object> result = new LinkedHashMap<>(source);
        Object nodeRows = result.get("nodes");
        if (nodeRows instanceof Collection<?> rows) {
            List<Map<String, Object>> nodes = new ArrayList<>();
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map) {
                    Map<String, Object> decorated = node(text(map.get("id")));
                    decorated.put("distance", map.get("distance"));
                    decorated.put("predecessor", map.get("predecessor"));
                    if (map.containsKey("business_match")) {
                        decorated.put("business_match", map.get("business_match"));
                    }
                    nodes.add(decorated);
                }
            }
            result.put("nodes", nodes);
        }
        Object edgeRows = result.get("edges");
        if (edgeRows instanceof Collection<?> rows) {
            String level = text(result.get("level"));
            List<Map<String, Object>> edges = new ArrayList<>();
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map) {
                    Map<String, Object> edge = copy(map);
                    List<Integer> indexes =
                            graph.edgeRelationIndexes(
                                    level, text(edge.get("source")), text(edge.get("target")));
                    if (Boolean.TRUE.equals(edge.get("business_evidence_scoped"))) {
                        Set<Integer> selected =
                                graph.business()
                                        .evidenceIndexes(
                                                text(result.get("business_tag")),
                                                text(result.get("root")),
                                                "proven");
                        indexes = indexes.stream().filter(selected::contains).toList();
                    }
                    long mapped =
                            indexes.stream()
                                    .map(graph.relationRecords()::get)
                                    .filter(
                                            item ->
                                                    Boolean.TRUE.equals(
                                                            item.get("mapping_applied")))
                                    .count();
                    Set<String> lines = new TreeSet<>();
                    indexes.stream()
                            .map(graph.relationRecords()::get)
                            .map(item -> text(item.get("business_line")))
                            .filter(value -> !value.isBlank())
                            .forEach(lines::add);
                    edge.put("mapping_evidence_count", mapped);
                    edge.put("business_lines", List.copyOf(lines));
                    edges.add(edge);
                }
            }
            result.put("edges", edges);
        }
        result.put("lineage_view", "mapped");
        result.put("scope", "explicit_sources_with_table_mapping");
        result.put("mapping_rule", "table_mapping_and_same_name_field");
        return result;
    }

    /** 保存固定快照数据，不按查询条件缓存；保留字段边界以支持子串匹配。 */
    private Map<String, List<String>> buildSearchText() {
        Map<String, List<String>> index = new java.util.LinkedHashMap<>();
        graph.streamEntityRecordsForStorage()
                .forEach(
                        row -> {
                            String id = text(row.get("id"));
                            Map<String, Object> item = node(id);
                            Set<String> terms = new LinkedHashSet<>();
                            for (String field :
                                    List.of(
                                            "id",
                                            "qualified_name",
                                            "display_qualified_name",
                                            "chinese_name",
                                            "table_chinese_name")) {
                                String value = text(item.get(field)).toUpperCase(Locale.ROOT);
                                if (!value.isEmpty()) {
                                    terms.add(value);
                                }
                            }
                            if (item.get("original_names") instanceof Collection<?> names) {
                                for (Object name : names) {
                                    String value = text(name).toUpperCase(Locale.ROOT);
                                    if (!value.isEmpty()) {
                                        terms.add(value);
                                    }
                                }
                            }
                            if (metadata.enabled()
                                    && item.get("original_ids") instanceof Collection<?> ids) {
                                for (Object sourceId : ids) {
                                    String ref =
                                            text(sourceId)
                                                    .substring(text(sourceId).indexOf(':') + 1);
                                    String app = ScopedReference.application(ref);
                                    if (!app.isEmpty()) {
                                        Map<String, Object> sourceName =
                                                metadata.lookup(app, ScopedReference.plain(ref));
                                        terms.add(
                                                text(sourceName.get("chinese_name"))
                                                        .toUpperCase(Locale.ROOT));
                                        terms.add(
                                                text(sourceName.get("table_chinese_name"))
                                                        .toUpperCase(Locale.ROOT));
                                    }
                                }
                            }
                            index.put(id, List.copyOf(terms));
                        });
        return java.util.Map.copyOf(index);
    }

    private boolean matches(String nodeId, String needle) {
        for (String value : searchText.getOrDefault(nodeId, List.of())) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Map<String, Object>> buildNodeMetadata(ProjectionPlan plan) {
        Map<String, Map<String, Object>> result = new java.util.LinkedHashMap<>();
        Map<String, Map<String, Object>> pendingById = new java.util.LinkedHashMap<>();
        pendingFields.forEach(item -> pendingById.put(text(item.get("node_id")), item));
        for (Map.Entry<String, List<Map<String, Object>>> entry : plan.groups.entrySet()) {
            String canonical = entry.getKey();
            List<Map<String, Object>> members =
                    entry.getValue().stream()
                            .sorted(Comparator.comparing(item -> text(item.get("qualified_name"))))
                            .toList();
            Map<String, Object> preferred =
                    members.stream()
                            .filter(item -> canonical.equals(item.get("id")))
                            .findFirst()
                            .orElse(members.get(0));
            Set<String> sheets = new TreeSet<>();
            boolean changed = false;
            boolean configured = false;
            List<Map<String, Object>> memberRows = new java.util.ArrayList<>();
            for (Map<String, Object> member : members) {
                String originalTable =
                        text(member.get("id"))
                                .substring(text(member.get("id")).indexOf(':') + 1)
                                .split("::", 2)[0];
                sheets.addAll(mapper.sheets(originalTable));
                changed |= !mapper.mappedTable(originalTable).equals(originalTable);
                configured |= mapper.mappings().containsKey(originalTable);
                memberRows.add(
                        result(
                                "id",
                                member.get("id"),
                                "qualified_name",
                                member.get("qualified_name"),
                                "defined",
                                member.get("defined"),
                                "defined_lines",
                                member.get("defined_lines"),
                                "referenced_lines",
                                member.get("referenced_lines"),
                                "field_count",
                                original.childIds(text(member.get("id"))).size()));
            }
            String physicalTable =
                    canonical.startsWith(COLUMN_PREFIX)
                            ? text(graph.node(canonical).get("parent_id"))
                            : canonical;
            String mappingStatus =
                    plan.originalNodes.containsKey(physicalTable)
                            ? "connected"
                            : "target_table_missing";
            Map<String, Object> metadata =
                    result(
                            "original_qualified_name",
                            preferred.get("qualified_name"),
                            "original_names",
                            members.stream().map(item -> text(item.get("qualified_name"))).toList(),
                            "original_ids",
                            members.stream().map(item -> text(item.get("id"))).toList(),
                            "mapping_member_count",
                            members.size(),
                            "mapping_pending",
                            false,
                            "mapping_grouped",
                            members.stream().anyMatch(item -> !canonical.equals(item.get("id"))),
                            "mapping_members",
                            memberRows,
                            "mapping_sheets",
                            List.copyOf(sheets),
                            "mapping_changed",
                            changed,
                            "mapping_configured",
                            configured,
                            "mapping_status",
                            mappingStatus);
            if (pendingById.containsKey(canonical)) {
                Map<String, Object> pending = pendingById.get(canonical);
                metadata.put("mapping_pending", true);
                metadata.put("mapping_status", pending.get("reason"));
                metadata.put("mapping_message", pending.get("message"));
                metadata.put("mapping_candidate", pending.get("target"));
            }
            result.put(canonical, Map.copyOf(metadata));
        }
        return java.util.Map.copyOf(result);
    }

    private Map<String, Object> buildSummary(ProjectionPlan plan) {
        long originalTables =
                plan.originalNodes.values().stream()
                        .filter(item -> "table".equals(item.get("type")))
                        .count();
        long businessTables =
                plan.groups.entrySet().stream()
                        .filter(item -> item.getKey().startsWith(TABLE_PREFIX))
                        .count();
        long groupedTables =
                plan.groups.entrySet().stream()
                        .filter(
                                item ->
                                        item.getKey().startsWith(TABLE_PREFIX)
                                                && item.getValue().size() > 1)
                        .count();
        long matchedFields =
                plan.originalNodes.values().stream()
                        .filter(item -> "column".equals(item.get("type")))
                        .filter(
                                item ->
                                        !text(item.get("id"))
                                                .equals(plan.aliases.get(item.get("id"))))
                        .count();
        Set<String> pendingTables = new LinkedHashSet<>();
        Map<String, Long> reasons = new TreeMap<>();
        for (Map<String, Object> pending : pendingFields) {
            pendingTables.add(text(pending.get("source")).split("::", 2)[0]);
            reasons.merge(text(pending.get("reason")), 1L, Long::sum);
        }
        return Map.copyOf(
                result(
                        "grouped_tables",
                        groupedTables,
                        "original_tables",
                        originalTables,
                        "business_tables",
                        businessTables,
                        "matched_source_fields",
                        matchedFields,
                        "pending_fields",
                        pendingFields.size(),
                        "pending_source_tables",
                        pendingTables.size(),
                        "pending_reasons",
                        reasons));
    }

    private Map<String, Object> mappingBasis(String... originalIds) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String originalId : originalIds) {
            if ((!originalId.startsWith(COLUMN_PREFIX) && !originalId.startsWith(TABLE_PREFIX))
                    || !seen.add(originalId)) {
                continue;
            }
            String value = originalId.substring(originalId.indexOf(':') + 1);
            String originalTable = value.split("::", 2)[0];
            String target = mapper.mappedTable(originalTable);
            if (!target.equals(originalTable)) {
                rows.add(
                        result(
                                "source",
                                originalTable,
                                "target",
                                target,
                                "sheets",
                                mapper.sheets(originalTable),
                                "field_status",
                                isPending(aliases.getOrDefault(originalId, originalId))
                                        ? "pending"
                                        : "same_name"));
            }
        }
        return rows.isEmpty()
                ? Map.of()
                : result(
                        "storage_source",
                        mapper.summary().get("storage_source"),
                        "workbook",
                        mapper.summary().get("workbook"),
                        "fingerprint",
                        mapper.summary().get("fingerprint"),
                        "configuration_fingerprint",
                        mapper.summary().get("configuration_fingerprint"),
                        "rule",
                        "table_mapping_and_same_name_field",
                        "rows",
                        rows);
    }

    private boolean isPending(String nodeId) {
        return Boolean.TRUE.equals(
                nodeMetadata.getOrDefault(nodeId, Map.of()).get("mapping_pending"));
    }

    private String optionalResolve(String nodeId) {
        return nodeId == null || nodeId.isBlank() ? "" : resolve(nodeId);
    }

    private static Map<String, Object> copy(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(text(key), value));
        return result;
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

    private static final class ProjectionPlan {
        private final TableNameMapper mapper;
        private final Map<String, Map<String, Object>> originalNodes =
                new java.util.LinkedHashMap<>();
        private final Map<String, String> aliases = new java.util.LinkedHashMap<>();
        private final Map<String, LineageGraph.ColumnProjection> columns =
                new java.util.LinkedHashMap<>();
        private final Map<String, List<Map<String, Object>>> groups =
                new java.util.LinkedHashMap<>();
        private final List<Map<String, Object>> pendingFields = new java.util.ArrayList<>();

        private ProjectionPlan(TableNameMapper mapper) {
            this.mapper = mapper;
        }

        private static ProjectionPlan build(LineageGraph original, TableNameMapper mapper) {
            ProjectionPlan plan = new ProjectionPlan(mapper);
            for (String id : original.nodeIds()) {
                plan.originalNodes.put(id, original.node(id));
            }
            for (Map<String, Object> node : plan.originalNodes.values()) {
                if ("table".equals(node.get("type"))) {
                    String canonical =
                            TABLE_PREFIX
                                    + mapper.mappedTable(
                                            text(node.get("id")).substring(TABLE_PREFIX.length()));
                    plan.alias(node, canonical);
                } else if ("constant".equals(node.get("type"))) {
                    plan.alias(node, text(node.get("id")));
                }
            }
            for (Map<String, Object> node : plan.originalNodes.values()) {
                if (!"column".equals(node.get("type"))) {
                    continue;
                }
                String originalId = text(node.get("id"));
                String originalParent = text(node.get("parent_id"));
                String parent = plan.aliases.get(originalParent);
                String candidate =
                        COLUMN_PREFIX
                                + parent.substring(TABLE_PREFIX.length())
                                + "::"
                                + node.get("name");
                boolean pending =
                        !parent.equals(originalParent)
                                && !plan.originalNodes.containsKey(candidate);
                String canonical = pending ? originalId : candidate;
                plan.alias(node, canonical);
                String qualified = canonical.substring(COLUMN_PREFIX.length());
                plan.columns.put(
                        originalId.substring(COLUMN_PREFIX.length()),
                        new LineageGraph.ColumnProjection(
                                qualified, parent.substring(TABLE_PREFIX.length())));
                if (pending) {
                    String reason =
                            plan.originalNodes.containsKey(parent)
                                    ? "field_missing"
                                    : "target_table_missing";
                    String target =
                            parent.substring(TABLE_PREFIX.length()) + "::" + node.get("name");
                    plan.pendingFields.add(
                            result(
                                    "source",
                                    node.get("qualified_name"),
                                    "target",
                                    target,
                                    "original_id",
                                    originalId,
                                    "business_table",
                                    parent.substring(TABLE_PREFIX.length()),
                                    "node_id",
                                    canonical,
                                    "reason",
                                    reason,
                                    "sheets",
                                    mapper.sheets(originalParent.substring(TABLE_PREFIX.length())),
                                    "message",
                                    reason.equals("field_missing")
                                            ? "B表的现有字段记录中未找到同名字段"
                                            : "B表尚未出现在已导入数据中"));
                }
            }
            java.util.Set<String> canonicalIds = new LinkedHashSet<>();
            canonicalIds.addAll(plan.aliases.values());
            for (String canonical : canonicalIds) {
                plan.aliases.putIfAbsent(canonical, canonical);
            }
            return plan;
        }

        private void alias(Map<String, Object> node, String canonical) {
            aliases.put(text(node.get("id")), canonical);
            groups.computeIfAbsent(canonical, key -> new ArrayList<>()).add(node);
        }

        /** 运行时查询只需要这些不可变字段，无需保留构建期分组和完整节点详情。 */
        private LineageGraph.ColumnProjector projector() {
            return new ColumnMapping(java.util.Map.copyOf(columns), mapper);
        }
    }

    private static final class ColumnMapping implements LineageGraph.ColumnProjector {
        private final Map<String, LineageGraph.ColumnProjection> columns;
        private final TableNameMapper mapper;

        private ColumnMapping(
                Map<String, LineageGraph.ColumnProjection> columns, TableNameMapper mapper) {
            this.columns = columns;
            this.mapper = mapper;
        }

        @Override
        public LineageGraph.ColumnProjection project(String qualifiedName) {
            LineageGraph.ColumnProjection projection =
                    columns.get(qualifiedName.toUpperCase(Locale.ROOT));
            if (projection != null) {
                return projection;
            }
            String normalized = qualifiedName.toUpperCase(Locale.ROOT);
            int separator = normalized.lastIndexOf("::");
            String table = normalized.substring(0, separator);
            String mapped = mapper.mappedTable(table);
            return new LineageGraph.ColumnProjection(
                    mapped + normalized.substring(separator), mapped);
        }
    }
}
