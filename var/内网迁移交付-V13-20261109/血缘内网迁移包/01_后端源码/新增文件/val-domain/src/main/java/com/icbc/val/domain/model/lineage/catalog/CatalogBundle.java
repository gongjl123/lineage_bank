package com.icbc.val.domain.model.lineage.catalog;

import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 经过校验的不可变目录配置；补丁中未出现的记录保持原样，不解释为删除。 */
public record CatalogBundle(
        TableNameMapper mapper, NameDictionary dictionary, DqcMetadataCatalog metadata) {
    public CatalogBundle(TableNameMapper mapper, NameDictionary dictionary) {
        this(mapper, dictionary, DqcMetadataCatalog.disabled());
    }

    public CatalogBundle withMetadata(DqcMetadataCatalog value) {
        return new CatalogBundle(mapper, dictionary, value);
    }

    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Set<String> NAME_KEYS =
            Set.of(
                    "source_type",
                    "table_name_en",
                    "table_name_cn",
                    "field_name_en",
                    "field_name_cn",
                    "source_file",
                    "source_locations",
                    "operation");

    public Map<String, Object> content() {
        Map<String, Object> result =
                new LinkedHashMap<>(
                        Map.of(
                                "format_version",
                                metadata.enabled() ? 2 : 1,
                                "names",
                                dictionary.entries(),
                                "sources",
                                ((List<?>) dictionary.summary().get("sources"))
                                        .stream()
                                                .sorted(
                                                        java.util.Comparator.comparing(
                                                                CatalogBundle::encode))
                                                .distinct()
                                                .toList(),
                                "mappings",
                                mappingRows(mapper),
                                "mapping_workbook",
                                mapper.summary().get("workbook"),
                                "mapping_fingerprint",
                                mapper.summary().get("fingerprint")));
        if (metadata.enabled()) {
            result.put("metadata", metadata.content());
        }
        return result;
    }

    public String fingerprint() {
        return LineageDigestUtils.sha256(encode(content()));
    }

    public static CatalogBundle restore(Map<String, Object> content) {
        if (content == null
                || !(content.get("format_version") instanceof Number version)
                || (version.doubleValue() != 1.0 && version.doubleValue() != 2.0)) {
            throw new IllegalArgumentException("Catalog storage format must be 1 or 2");
        }
        NameDictionary names =
                new NameDictionary(
                        rows(content, "names"), rows(content, "sources"), "database", null);
        return new CatalogBundle(
                mapper(
                        rows(content, "mappings"),
                        text(content.get("mapping_workbook")),
                        text(content.get("mapping_fingerprint"))),
                names,
                content.get("metadata") instanceof Map<?, ?> value
                        ? DqcMetadataCatalog.restore(stringMap(value))
                        : DqcMetadataCatalog.disabled());
    }

    public CatalogBundle merge(Map<String, Object> patch) {
        requireVersion(patch);
        requireKeys(patch, Set.of("format_version", "names", "mappings", "sources", "note"));
        if (metadata.enabled() && (patch.containsKey("names") || patch.containsKey("sources"))) {
            throw new IllegalArgumentException("DQC 已启用，中文元数据请在 DQC 主数据中维护后刷新");
        }
        if (patch.containsKey("note")
                && (!(patch.get("note") instanceof String note) || note.length() > 1000)) {
            throw new IllegalArgumentException(
                    "Catalog note must be a string of at most 1000 characters");
        }
        Map<String, Map<String, Object>> names = index(dictionary.entries(), true);
        apply(names, rows(patch, "names"), true);
        Map<String, Map<String, Object>> mappings = index(mappingRows(mapper), false);
        apply(mappings, rows(patch, "mappings"), false);
        Map<String, Map<String, Object>> sources = new TreeMap<>();
        for (Map<String, Object> source : rows(content(), "sources")) {
            sources.put(encode(source), source);
        }
        for (Map<String, Object> source : rows(patch, "sources")) {
            sources.put(encode(source), source);
        }
        NameDictionary mergedNames =
                new NameDictionary(
                        List.copyOf(names.values()),
                        List.copyOf(sources.values()),
                        "database",
                        null);
        TableNameMapper mergedMapper =
                List.copyOf(mappings.values()).equals(mappingRows(mapper))
                        ? mapper
                        : mapper(List.copyOf(mappings.values()), "catalog-maintenance", "");
        return new CatalogBundle(mergedMapper, mergedNames, metadata);
    }

    private static Map<String, Object> stringMap(Map<?, ?> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        value.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    public Map<String, Object> differences(CatalogBundle next) {
        return Map.of(
                "names",
                diff(index(dictionary.entries(), true), index(next.dictionary.entries(), true)),
                "mappings",
                diff(index(mappingRows(mapper), false), index(mappingRows(next.mapper), false)),
                "sources_changed",
                !content().get("sources").equals(next.content().get("sources")));
    }

    private static Map<String, Object> diff(
            Map<String, Map<String, Object>> before, Map<String, Map<String, Object>> after) {
        Set<String> keys = new java.util.TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        List<Map<String, Object>> changes = new ArrayList<>();
        int added = 0;
int updated = 0;
int deleted = 0;

        for (String key : keys) {
            Map<String, Object> old = before.get(key);
Map<String, Object> value = after.get(key);

            if (java.util.Objects.equals(old, value)) {
                continue;
            }
            String operation;
            if (old == null) {
                added++;
                operation = "added";
            } else if (value == null) {
                deleted++;
                operation = "deleted";
            } else {
                updated++;
                operation = "updated";
            }
            changes.add(
                    Map.of(
                            "key",
                            key,
                            "operation",
                            operation,
                            "before",
                            old == null ? Map.of() : old,
                            "after",
                            value == null ? Map.of() : value));
        }
        return Map.of("added", added, "updated", updated, "deleted", deleted, "changes", changes);
    }

    private static void apply(
            Map<String, Map<String, Object>> destination,
            List<Map<String, Object>> rows,
            boolean names) {
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> input : rows) {
            requireKeys(
                    input,
                    names
                            ? NAME_KEYS
                            : Set.of(
                                    "source",
                                    "target",
                                    "sheets",
                                    "operation",
                                    "source_application",
                                    "target_application"));
            Map<String, Object> row = new LinkedHashMap<>(input);
            String operation = text(row.getOrDefault("operation", "upsert"));
            row.remove("operation");
            if (!Set.of("upsert", "delete").contains(operation)) {
                throw new IllegalArgumentException("Catalog operation must be upsert or delete");
            }
            if (names) {
                row.put("source_type", required(row, "source_type").toLowerCase(Locale.ROOT));
                row.put("table_name_en", required(row, "table_name_en").toUpperCase(Locale.ROOT));
                row.put("field_name_en", required(row, "field_name_en").toUpperCase(Locale.ROOT));
                if (operation.equals("upsert")) {
                    required(row, "table_name_cn");
                    required(row, "field_name_cn");
                    Map<String, Object> previous =
                            destination.getOrDefault(key(row, true), Map.of());
                    row.putIfAbsent("source_file", previous.getOrDefault("source_file", ""));
                    row.putIfAbsent(
                            "source_locations",
                            previous.getOrDefault("source_locations", List.of()));
                    row.put("source_locations", strings(row, "source_locations"));
                    if (!(row.get("source_file") instanceof String)) {
                        throw new IllegalArgumentException("source_file must be a string");
                    }
                }
            } else {
                row.put("source", table(required(row, "source")));
                if (row.containsKey("source_application")) {
                    row.put(
                            "source_application",
                            DqcMetadataCatalog.application(required(row, "source_application")));
                }
                if (operation.equals("upsert")
                        && row.containsKey("source_application")
                                != row.containsKey("target_application")) {
                    throw new IllegalArgumentException("湖表关系须同时指定来源应用和目标应用");
                }
                if (row.containsKey("target_application")) {
                    row.put(
                            "target_application",
                            DqcMetadataCatalog.application(required(row, "target_application")));
                }
                if (operation.equals("upsert")) {
                    row.put("target", table(required(row, "target")));
                    row.putIfAbsent(
                            "sheets",
                            destination
                                    .getOrDefault(key(row, false), Map.of())
                                    .getOrDefault("sheets", List.of()));
                    row.put("sheets", strings(row, "sheets"));
                }
            }
            String key = key(row, names);
            if (!seen.add(key)) {
                throw new IllegalArgumentException("Duplicate catalog key in one patch: " + key);
            }
            if (operation.equals("delete")) {
                destination.remove(key);
            } else {
                destination.put(key, row);
            }
        }
    }

    private static List<String> strings(Map<String, Object> row, String key) {
        Object value = row.getOrDefault(key, List.of());
        if (!(value instanceof Collection<?> values)
                || values.stream().anyMatch(item -> !(item instanceof String))) {
            throw new IllegalArgumentException(key + " must be an array of strings");
        }
        return values.stream().map(Object::toString).distinct().sorted().toList();
    }

    private static String required(Map<String, Object> row, String key) {
        if (!(row.get(key) instanceof String value)
                || value.isBlank()
                || !value.equals(value.trim())) {
            throw new IllegalArgumentException("Catalog requires a nonblank string: " + key);
        }
        return value;
    }

    private static String table(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_$]*(\\.[A-Za-z_][A-Za-z0-9_$]*)+")) {
            throw new IllegalArgumentException("Expected a qualified table name: " + value);
        }
        return value.toUpperCase(Locale.ROOT);
    }

    private static TableNameMapper mapper(
            List<Map<String, Object>> rows, String workbook, String fingerprint) {
        Map<String, Map<String, Object>> checked = new TreeMap<>();
        apply(checked, rows, false);
        Map<String, String> mappings = new TreeMap<>();
        Map<String, Collection<String>> sheets = new TreeMap<>();
        checked.values()
                .forEach(
                        row -> {
                            mappings.put(
                                    key(row, false),
                                    com.icbc.val.domain.model.lineage.graph.ScopedReference.encode(
                                            text(row.get("target_application")),
                                            text(row.get("target"))));
                            sheets.put(key(row, false), strings(row, "sheets"));
                        });
        return new TableNameMapper(mappings, sheets, workbook, fingerprint, "database", null);
    }

    private static List<Map<String, Object>> mappingRows(TableNameMapper mapper) {
        return new TreeMap<>(mapper.mappings())
                .entrySet().stream()
                        .map(
                                item -> {
                                    Map<String, Object> row = new LinkedHashMap<>();
                                    row.put(
                                            "source",
                                            com.icbc.val.domain.model.lineage.graph.ScopedReference
                                                    .plain(item.getKey()));
                                    row.put(
                                            "target",
                                            com.icbc.val.domain.model.lineage.graph.ScopedReference
                                                    .plain(item.getValue()));
                                    row.put("sheets", mapper.sheets(item.getKey()));
                                    String app =
                                            com.icbc.val.domain.model.lineage.graph.ScopedReference
                                                    .application(item.getKey());
                                    if (!app.isEmpty()) {
                                        row.put("source_application", app);
                                        row.put(
                                                "target_application",
                                                com.icbc.val.domain.model.lineage.graph
                                                        .ScopedReference.application(
                                                        item.getValue()));
                                    }
                                    return row;
                                })
                        .toList();
    }

    private static Map<String, Map<String, Object>> index(
            List<Map<String, Object>> rows, boolean names) {
        Map<String, Map<String, Object>> result = new TreeMap<>();
        rows.forEach(row -> result.put(key(row, names), row));
        return result;
    }

    private static String key(Map<String, Object> row, boolean names) {
        return names
                ? row.get("source_type")
                        + ":"
                        + row.get("table_name_en")
                        + ":"
                        + row.get("field_name_en")
                : com.icbc.val.domain.model.lineage.graph.ScopedReference.encode(
                        text(row.get("source_application")), text(row.get("source")));
    }

    private static void requireVersion(Map<String, Object> value) {
        if (value == null
                || !(value.get("format_version") instanceof Number version)
                || version.doubleValue() != 1.0) {
            throw new IllegalArgumentException("Catalog format_version must be 1");
        }
    }

    private static void requireKeys(Map<String, Object> value, Set<String> allowed) {
        if (!allowed.containsAll(value.keySet())) {
            throw new IllegalArgumentException(
                    "Unknown catalog properties: "
                            + value.keySet().stream()
                                    .filter(key -> !allowed.contains(key))
                                    .sorted()
                                    .toList());
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> value, String key) {
        Object items = value.getOrDefault(key, List.of());
        if (!(items instanceof List<?> list)
                || list.stream().anyMatch(row -> !(row instanceof Map<?, ?>))) {
            throw new IllegalArgumentException(key + " must be an array of objects");
        }
        return (List<Map<String, Object>>) items;
    }

    private static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Cannot serialize catalog", exception);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
