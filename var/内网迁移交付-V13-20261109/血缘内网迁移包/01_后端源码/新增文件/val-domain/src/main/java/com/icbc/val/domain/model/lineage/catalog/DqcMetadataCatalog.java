package com.icbc.val.domain.model.lineage.catalog;

import com.icbc.val.domain.model.lineage.query.LineageNameMatchDO;
import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 不可变 DQC 元数据快照；缺少中文名不会删除图对象或湖表映射。 */
public final class DqcMetadataCatalog {
    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .enable(
                            com.fasterxml.jackson.databind.SerializationFeature
                                    .ORDER_MAP_ENTRIES_BY_KEYS);
    private final boolean enabled;
    private final List<DqcTable> tables;
    private final List<DqcColumn> columns;
    private final Map<TableKey, List<DqcTable>> tableIndex = new LinkedHashMap<>();
    private final Map<ColumnKey, List<DqcColumn>> columnIndex = new LinkedHashMap<>();
    private final Map<String, List<String>> applications;
    private final List<Map<String, String>> issues;

    public DqcMetadataCatalog(boolean enabled, List<DqcTable> tables, List<DqcColumn> columns) {
        this.enabled = enabled;
        this.tables = tables.stream().sorted(Comparator.comparing(DqcTable::id)).toList();
        this.columns = columns.stream().sorted(Comparator.comparing(DqcColumn::id)).toList();
        List<Map<String, String>> problems = new ArrayList<>();
        Map<String, java.util.Set<String>> choices = new TreeMap<>();
        java.util.Set<String> tableIds = new java.util.HashSet<>();
        for (DqcTable table : this.tables) {
            if (!tableIds.add(table.id())) {
                throw new IllegalArgumentException("DQC 表 ID 重复：" + table.id());
            }
            try {
                String app = application(table.application());
                String schema = QualifiedReference.schemaFromLocation(table.dbSchema());
                String name = QualifiedReference.identifier(table.englishName());
                String use = text(table.isUse()).trim().toUpperCase(java.util.Locale.ROOT);
                if (use.equals("N")) {
                    continue;
                }
                if (!use.isEmpty() && !use.equals("Y")) {
                    throw new IllegalArgumentException("未知 is_use：" + use);
                }
                if (use.isEmpty()) {
                    problems.add(
                            issue("TABLE_STATUS_UNSPECIFIED", table.id(), "is_use 为空，按未明确停用保留"));
                }
                tableIndex
                        .computeIfAbsent(
                                new TableKey(app, schema, name), ignored -> new ArrayList<>())
                        .add(table);
                choices.computeIfAbsent(app, ignored -> new java.util.TreeSet<>()).add(schema);
            } catch (IllegalArgumentException invalid) {
                problems.add(issue("INVALID_TABLE_METADATA", table.id(), invalid.getMessage()));
            }
        }
        java.util.Set<String> columnIds = new java.util.HashSet<>();
        for (DqcColumn column : this.columns) {
            if (!columnIds.add(column.id())) {
                throw new IllegalArgumentException("DQC 字段 ID 重复：" + column.id());
            }
            try {
                if (!tableIds.contains(column.tableId())) {
                    throw new IllegalArgumentException("字段 table_id 未关联到表");
                }
                String name = QualifiedReference.identifier(column.englishName());
                columnIndex
                        .computeIfAbsent(
                                new ColumnKey(column.tableId(), name), ignored -> new ArrayList<>())
                        .add(column);
            } catch (IllegalArgumentException invalid) {
                problems.add(issue("INVALID_COLUMN_METADATA", column.id(), invalid.getMessage()));
            }
        }
        tableIndex.replaceAll((key, values) -> List.copyOf(values));
        columnIndex.replaceAll((key, values) -> List.copyOf(values));
        tableIndex.forEach(
                (key, values) -> {
                    if (values.size() > 1) {
                        problems.add(
                                issue(
                                        "AMBIGUOUS_TABLE",
                                        values.get(0).id(),
                                        key.application()
                                                + " / "
                                                + key.schema()
                                                + "."
                                                + key.table()));
                    }
                });
        columnIndex.forEach(
                (key, values) -> {
                    if (values.size() > 1) {
                        problems.add(
                                issue(
                                        "AMBIGUOUS_COLUMN",
                                        values.get(0).id(),
                                        "table_id=" + key.tableId() + " / " + key.column()));
                    }
                });
        Map<String, List<String>> appSchemas = new TreeMap<>();
        choices.forEach((app, schemas) -> appSchemas.put(app, List.copyOf(schemas)));
        this.applications = Collections.unmodifiableMap(appSchemas);
        this.issues = List.copyOf(problems);
    }

    public static DqcMetadataCatalog disabled() {
        return new DqcMetadataCatalog(false, List.of(), List.of());
    }

    public boolean enabled() {
        return enabled;
    }

    public Map<String, List<String>> applications() {
        return applications;
    }

    public List<Map<String, String>> issues() {
        return issues;
    }

    public Map<String, Object> lookup(String application, String reference) {
        QualifiedReference ref = QualifiedReference.parse(reference);
        List<DqcTable> found =
                tableIndex.getOrDefault(
                        new TableKey(application(application), ref.schema(), ref.table()),
                        List.of());
        String tableStatus;
        if (found.isEmpty()) {
            tableStatus = "unmatched";
        } else {
            if (found.size() > 1) {
                tableStatus = "ambiguous";
            } else {
                tableStatus = "matched";
            }
        }
        List<DqcColumn> fields =
                found.size() == 1 && !ref.column().isEmpty()
                        ? columnIndex.getOrDefault(
                                new ColumnKey(found.get(0).id(), ref.column()), List.of())
                        : List.of();
        String status;
        if (ref.column().isEmpty() || !tableStatus.equals("matched")) {
            status = tableStatus;
        } else {
            if (fields.isEmpty()) {
                status = "unmatched";
            } else {
                if (fields.size() > 1) {
                    status = "ambiguous";
                } else {
                    status = "matched";
                }
            }
        }
        String tableName = found.size() == 1 ? text(found.get(0).chineseName()) : "";
        String name;
        if (ref.column().isEmpty()) {
            name = tableName;
        } else {
            if (fields.size() == 1) {
                name = text(fields.get(0).chineseName());
            } else {
                name = "";
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("chinese_name", name);
        result.put("table_chinese_name", tableName);
        result.put("name_status", status);
        result.put("table_name_status", tableStatus);
        result.put("metadata_source", "dqc");
        result.put(
                "name_candidates",
                ref.column().isEmpty()
                        ? found.stream()
                                .map(t -> text(t.chineseName()))
                                .filter(s -> !s.isBlank())
                                .distinct()
                                .sorted()
                                .toList()
                        : fields.stream()
                                .map(c -> text(c.chineseName()))
                                .filter(s -> !s.isBlank())
                                .distinct()
                                .sorted()
                                .toList());
        result.put("name_dictionary_basis", List.of(Map.of("tables", found, "columns", fields)));
        result.put("name_missing", status.equals("matched") && name.isBlank());
        return result;
    }

    /** 中文名仅补充节点展示信息，保持加工依据 ID 和 SQL 原文的含义不变。 */
    public Map<String, Object> decorateResult(Map<String, Object> source) {
        if (!enabled) {
            return source;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach(
                (key, value) -> {
                    if (java.util.Set.of(
                                    "logic",
                                    "transform_logic",
                                    "metadata",
                                    "name_dictionary_basis",
                                    "mapping_basis",
                                    "content")
                            .contains(key)) {
                        result.put(key, value);
                    } else if (value instanceof Map<?, ?> map) {
                        result.put(key, decorateResult(stringMap(map)));
                    } else if (value instanceof List<?> list) {
                        result.put(
                                key,
                                list.stream()
                                        .map(
                                                item ->
                                                        item instanceof Map<?, ?> map
                                                                ? decorateResult(stringMap(map))
                                                                : item)
                                        .toList());
                    } else {
                        result.put(key, value);
                    }
                });
        for (String side : List.of("source", "target")) {
            if (source.containsKey("document")
                    && source.get(side) instanceof String id
                    && (id.startsWith("table:") || id.startsWith("column:"))) {
                String ref = id.substring(id.indexOf(':') + 1);
                String app =
                        com.icbc.val.domain.model.lineage.graph.ScopedReference.application(ref);
                String plain = com.icbc.val.domain.model.lineage.graph.ScopedReference.plain(ref);
                result.put(side + "_display_name", plain);
                if (!app.isEmpty()) {
                    result.put(side + "_chinese_name", lookup(app, plain).get("chinese_name"));
                }
            }
        }
        if (source.get("id") instanceof String id
                && (id.startsWith("table:") || id.startsWith("column:"))
                && source.get("qualified_name") instanceof String ref) {
            String app =
                    com.icbc.val.domain.model.lineage.graph.ScopedReference.application(
                            id.substring(id.indexOf(':') + 1));
            if (app.isEmpty()) {
                result.put("name_status", "not_applicable");
            } else {
                result.putAll(lookup(app, ref));
            }
        }
        return result;
    }

    public boolean matches(Map<String, Object> node, String query) {
        String needle = query == null ? "" : query.trim().toUpperCase(java.util.Locale.ROOT);
        if (needle.isEmpty()) {
            return true;
        }
        Map<String, Object> named = decorateResult(node);
        return java.util.stream.Stream.of(
                        "id", "qualified_name", "chinese_name", "table_chinese_name")
                .anyMatch(
                        key ->
                                String.valueOf(named.getOrDefault(key, ""))
                                        .toUpperCase(java.util.Locale.ROOT)
                                        .contains(needle));
    }

    /** 将可展示的中文名转为数据库搜索范围；歧义名称不参与匹配，与 matches 保持一致。 */
    public List<LineageNameMatchDO> rawSearchScope(String query) {
        String needle = query == null ? "" : query.trim().toUpperCase(java.util.Locale.ROOT);
        if (!enabled || needle.isEmpty()) {
            return List.of();
        }
        var matched = new ArrayList<LineageNameMatchDO>();
        var remaining = new java.util.HashMap<String, TableKey>();
        for (var entry : tableIndex.entrySet()) {
            if (entry.getValue().size() != 1) {
                continue;
            }
            var key = entry.getKey();
            var table = entry.getValue().get(0);
            if (text(table.chineseName()).toUpperCase(java.util.Locale.ROOT).contains(needle)) {
                matched.add(
                        new LineageNameMatchDO(key.application(), key.schema(), key.table(), ""));
                checkSearchScope(matched.size());
            } else {
                remaining.put(table.id(), key);
            }
        }
        for (var entry : columnIndex.entrySet()) {
            var key = remaining.get(entry.getKey().tableId());
            if (key == null || entry.getValue().size() != 1) {
                continue;
            }
            if (text(entry.getValue().get(0).chineseName())
                    .toUpperCase(java.util.Locale.ROOT)
                    .contains(needle)) {
                matched.add(
                        new LineageNameMatchDO(
                                key.application(),
                                key.schema(),
                                key.table(),
                                entry.getKey().column()));
                checkSearchScope(matched.size());
            }
        }
        return List.copyOf(matched);
    }

    private void checkSearchScope(int size) {
        if (size > 200) {
            throw new LineageReadLimitException("中文名匹配范围过大，请输入更具体的名称");
        }
    }

    private static Map<String, Object> stringMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    /** 预览样本数量受限，但统计总数完整；按主键识别删除记录。 */
    public Map<String, Object> differences(DqcMetadataCatalog next) {
        return Map.of(
                "tables",
                difference(tables, next.tables, DqcTable::id),
                "columns",
                difference(columns, next.columns, DqcColumn::id));
    }

    private static <T> Map<String, Object> difference(
            List<T> previous, List<T> next, java.util.function.Function<T, String> key) {
        Map<String, T> before = new TreeMap<>();
Map<String, T> after = new TreeMap<>();

        previous.forEach(row -> before.put(key.apply(row), row));
        next.forEach(row -> after.put(key.apply(row), row));
        java.util.Set<String> ids = new java.util.TreeSet<>(before.keySet());
        ids.addAll(after.keySet());
        int added = 0;
int updated = 0;
int deleted = 0;

        List<Map<String, Object>> changes = new ArrayList<>();
        for (String id : ids) {
            T old = before.get(id);
T value = after.get(id);

            if (java.util.Objects.equals(old, value)) {
                continue;
            }
            String operation;
            if (old == null) {
                operation = "added";
            } else {
                if (value == null) {
                    operation = "deleted";
                } else {
                    operation = "updated";
                }
            }
            if (old == null) {
                added++;
            } else if (value == null) {
                deleted++;
            } else {
                updated++;
            }
            if (changes.size() < 50) {
                changes.add(
                        Map.of(
                                "id",
                                id,
                                "operation",
                                operation,
                                "before",
                                old == null ? Map.of() : old,
                                "after",
                                value == null ? Map.of() : value));
            }
        }
        return Map.of(
                "added",
                added,
                "updated",
                updated,
                "deleted",
                deleted,
                "changes",
                changes,
                "truncated",
                added + updated + deleted > changes.size());
    }

    public Map<String, Object> content() {
        return Map.of("enabled", enabled, "tables", tables, "columns", columns);
    }

    public static DqcMetadataCatalog restore(Map<String, Object> content) {
        if (!Boolean.TRUE.equals(content.get("enabled"))) {
            return disabled();
        }
        var tableType = JSON.getTypeFactory().constructCollectionType(List.class, DqcTable.class);
        var columnType = JSON.getTypeFactory().constructCollectionType(List.class, DqcColumn.class);
        return new DqcMetadataCatalog(
                true,
                JSON.convertValue(content.get("tables"), tableType),
                JSON.convertValue(content.get("columns"), columnType));
    }

    public String fingerprint() {
        try {
            return LineageDigestUtils.sha256(JSON.writeValueAsString(content()));
        } catch (java.io.IOException error) {
            throw new IllegalStateException("Cannot fingerprint DQC metadata", error);
        }
    }

    public static String application(String value) {
        String app = text(value).trim();
        if (app.isEmpty() || app.length() > 100 || app.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("应用名称不能为空、包含控制字符或超过 100 字符");
        }
        return app;
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static Map<String, String> issue(String code, String id, String detail) {
        return Map.of("code", code, "id", text(id), "detail", detail);
    }

    private record TableKey(String application, String schema, String table) {}

    private record ColumnKey(String tableId, String column) {}
}
