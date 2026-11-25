package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

final class LiveMappedNodes {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final NamedParameterJdbcTemplate jdbc;
    private final LiveTableMappings mappings;
    private final LiveMappedEdges edges;
    private final Function<String,String> table;
    private final int limit;

    LiveMappedNodes(NamedParameterJdbcTemplate jdbc, LiveTableMappings mappings, LiveMappedEdges edges,
            Function<String,String> table, int limit) {
        this.jdbc = jdbc;
        this.mappings = mappings;
        this.edges = edges;
        this.table = table;
        this.limit = limit;
    }

    List<LineageProjectionRecordDO> nodes(List<String> ids, List<LineageProjectionRecordDO> published) {
        Set<String> physical = mappings.physical(ids);
        var groups = new HashMap<String,List<Map<String,Object>>>();
        for (var batch : LiveTableMappings.batches(physical)) {
            jdbc.query("SELECT id,detail FROM " + table.apply("entities") + " WHERE id IN (:keys) ORDER BY id",
                    Map.of("keys", batch), rows -> {
                        var key = mappings.canonical(rows.getString(1));
                        groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(parse(rows.getString(2)));
                    });
        }
        var previous = new HashMap<String,Map<String,Object>>();
        published.forEach(row -> previous.put(row.id(), row.detail()));
        var result = new ArrayList<LineageProjectionRecordDO>();
        for (String id : ids) {
            var members = groups.get(id);
            if (members != null) {
                result.add(new LineageProjectionRecordDO(id, build(id, members, previous.get(id))));
            }
        }
        return result;
    }

    private Map<String,Object> parse(String value) {
        try {
            return JSON.readValue(value, new TypeReference<Map<String,Object>>() {});
        } catch (java.io.IOException invalid) {
            throw new LineageStorageException("读取原始节点失败", invalid);
        }
    }

    private Map<String,Object> build(String id, List<Map<String,Object>> members, Map<String,Object> previous) {
        members.sort(Comparator.comparing(row -> (String) row.get("qualified_name")));
        var ids = members.stream().map(row -> (String) row.get("id")).toList();
        var preferred = members.stream().filter(row -> id.equals(row.get("id"))).findFirst().orElse(members.get(0));
        var value = new LinkedHashMap<>(preferred);
        if (previous != null) {
            value.putAll(previous);
        }
        if (!id.startsWith("constant:")) {
            identity(id, members, preferred, value);
            value.put("original_ids", ids);
            value.put("mapping_member_count", members.size());
            value.put("mapping_grouped", ids.stream().anyMatch(key -> !id.equals(key)));
            value.put("mapping_changed", ids.stream().anyMatch(key -> !LiveTableMappings.tableOf(key).equals(mappings.targetTable(key))));
            var physicalTables = ids.stream().map(LiveTableMappings::tableOf).distinct().toList();
            var sheets = new TreeSet<String>();
            boolean configured = false;
            for (var batch : LiveTableMappings.batches(physicalTables)) {
                for (String raw : jdbc.queryForList("SELECT source_sheets FROM " + table.apply("fsis_table_mappings")
                        + " WHERE source_table IN (:keys)", Map.of("keys", batch), String.class)) {
                    configured = true;
                    try {
                        sheets.addAll(JSON.readValue(raw, new TypeReference<List<String>>() {}));
                    } catch (java.io.IOException invalid) {
                        throw new LineageStorageException("读取湖表映射来源失败", invalid);
                    }
                }
            }
            value.put("mapping_configured", configured);
            value.put("mapping_sheets", List.copyOf(sheets));
            childMetrics(id, members, value);
        }
        value.put("lineage_view", "mapped");
        String level = id.startsWith("table:") ? "table" : "column";
        var first = edges.read(new LineageNeighborQueryDO(List.of(id), level, "both", true, true, 0, 500));
        var pairs = new ArrayList<>(first.items());
        for (int offset = 500; offset < first.total(); offset += 500) {
            pairs.addAll(edges.read(new LineageNeighborQueryDO(List.of(id), level, "both", true, true, offset, 500)).items());
        }
        value.put("upstream_count", pairs.stream().filter(pair -> id.equals(pair.target()) && !id.equals(pair.source())).count());
        value.put("downstream_count", pairs.stream().filter(pair -> id.equals(pair.source()) && !id.equals(pair.target())).count());
        value.put("self_reference_count", pairs.stream().filter(pair -> id.equals(pair.source()) && id.equals(pair.target())).mapToLong(LineageNeighborDO::evidenceCount).sum());
        return value;
    }

    private void identity(String id, List<Map<String,Object>> rows, Map<String,Object> preferred, Map<String,Object> value) {
        String tableId = LiveTableMappings.tableOf(id);
        boolean field = id.startsWith("column:");
        String parent = field ? mappings.targetTable(id) : tableId;
        String plain = ScopedReference.plain(tableId);
        String name = plain.substring(plain.lastIndexOf('.') + 1);
        String ref = plain;
        if (field) {
            name = id.substring(id.lastIndexOf("::") + 2);
            ref = plain + "::" + name;
        }
        var names = rows.stream().map(row -> row.get("qualified_name")).toList();
        value.put("id", id);
        value.put("name", name);
        value.put("qualified_name", ref);
        value.put("namespace", plain.substring(0, plain.lastIndexOf('.')));
        String app = ScopedReference.application(tableId);
        if (!app.isEmpty()) {
            value.put("schema", com.icbc.val.domain.model.lineage.catalog.QualifiedReference.parse(plain).schema());
            value.put("application", app);
        }
        value.put("parent_id", field ? "table:" + parent : null);
        value.put("display_table", ScopedReference.plain(parent));
        String displayRef = ScopedReference.plain(parent);
        if (field) {
            displayRef += "::" + name;
        }
        value.put("display_qualified_name", displayRef);
        value.put("original_names", names);
        value.put("original_qualified_name", preferred.get("qualified_name"));
        value.put("original_table", preferred.get("qualified_name").toString().split("::", 2)[0]);
        boolean pending = field && !parent.equals(tableId);
        value.put("mapping_pending", pending);
        for (String key : List.of("mapping_candidate", "mapping_message")) {
            value.remove(key);
        }
        boolean hasTarget = jdbc.queryForObject("SELECT COUNT(*) FROM " + table.apply("entities") + " WHERE id=:id",
                Map.of("id", "table:" + parent), Long.class) == 1;
        value.put("mapping_status", hasTarget ? "connected" : "target_table_missing");
        if (pending) {
            value.put("mapping_status", hasTarget ? "field_missing" : "target_table_missing");
            value.put("mapping_candidate", parent + "::" + name);
            value.put("mapping_message", hasTarget ? "B表的现有字段记录中未找到同名字段" : "B表尚未出现在已导入数据中");
        }
        for (String key : List.of("defined_lines", "referenced_lines")) {
            var lines = new TreeSet<String>();
            for (var row : rows) {
                if (row.get(key) instanceof Collection<?> values) {
                    values.forEach(item -> lines.add(item.toString()));
                }
            }
            value.put(key, List.copyOf(lines));
        }
        value.put("defined", rows.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("defined"))));
        value.put("unresolved", rows.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("unresolved"))));
    }

    private void childMetrics(String id, List<Map<String,Object>> rows, Map<String,Object> value) {
        var counts = new HashMap<String,Integer>();
        Set<String> children = new HashSet<>();
        Set<String> pending = new HashSet<>();
        var ids = rows.stream().map(row -> (String) row.get("id")).toList();
        if (id.startsWith("table:")) {
            for (var batch : LiveTableMappings.batches(ids)) {
                var fields = jdbc.queryForList("SELECT id FROM " + table.apply("entities") + " WHERE parent_id IN (:keys) LIMIT :cap",
                        Map.of("keys", batch, "cap", limit + 1), String.class);
                if (fields.size() > limit) {
                    throw new LineageReadLimitException("本次映射字段数超过读取上限");
                }
                mappings.prepare(fields);
                for (String field : fields) {
                    counts.merge("table:" + LiveTableMappings.tableOf(field), 1, Integer::sum);
                    String current = mappings.canonical(field);
                    children.add(current);
                    if (!LiveTableMappings.tableOf(current).equals(mappings.targetTable(field))) {
                        pending.add(current);
                    }
                }
            }
        }
        value.put("pending_field_count", pending.size());
        value.put("field_count", children.size());
        var members = new ArrayList<Map<String,Object>>();
        for (var row : rows) {
            var item = new LinkedHashMap<String,Object>();
            for (String key : List.of("id", "qualified_name", "defined", "defined_lines", "referenced_lines")) {
                item.put(key, row.get(key));
            }
            item.put("field_count", counts.getOrDefault(row.get("id"), 0));
            members.add(item);
        }
        value.put("mapping_members", members);
    }
}
