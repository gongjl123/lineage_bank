package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;
import java.util.*;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

final class LiveTableMappings {
    private final NamedParameterJdbcTemplate jdbc;
    private final String entities;
    private final String mappings;
    private final int limit;
    private final Map<String,String> targets = new HashMap<>();
    private final Map<String,Boolean> existing = new HashMap<>();
    private final Map<String,Set<String>> sources = new HashMap<>();

    LiveTableMappings(NamedParameterJdbcTemplate jdbc, Function<String,String> table, int limit) {
        this.jdbc = jdbc;
        this.entities = table.apply("entities");
        this.mappings = table.apply("fsis_table_mappings");
        this.limit = limit;
    }

    static String tableOf(String id) {
        String ref = id.substring(id.indexOf(':') + 1);
        int split = ref.lastIndexOf("::");
        return split < 0 ? ref : ref.substring(0, split);
    }

    static String rebase(String id, String target) {
        if (id.startsWith("column:")) {
            return "column:" + target + id.substring(id.lastIndexOf("::"));
        }
        return "table:" + target;
    }

    void prepare(Collection<String> ids) {
        var missing = ids.stream().filter(id -> !id.startsWith("constant:"))
                .map(LiveTableMappings::tableOf).distinct().filter(key -> !targets.containsKey(key)).toList();
        for (var batch : batches(missing)) {
            batch.forEach(key -> targets.put(key, key));
            jdbc.query("SELECT source_table,target_table FROM " + mappings + " WHERE source_table IN (:ids)",
                    Map.of("ids", batch), row -> { targets.put(row.getString(1), row.getString(2)); });
        }
        var candidates = ids.stream().filter(id -> id.startsWith("column:"))
                .filter(id -> !tableOf(id).equals(targetTable(id))).map(id -> rebase(id, targetTable(id))).toList();
        readExistence(candidates);
    }

    String targetTable(String id) {
        return targets.getOrDefault(tableOf(id), tableOf(id));
    }

    String canonical(String id) {
        if (id.startsWith("constant:") || tableOf(id).equals(targetTable(id))) {
            return id;
        }
        String candidate = rebase(id, targetTable(id));
        if (id.startsWith("column:") && !existing.getOrDefault(candidate, false)) {
            return id;
        }
        return candidate;
    }

    Set<String> physical(Collection<String> ids) {
        var missing = ids.stream().filter(id -> !id.startsWith("constant:"))
                .map(LiveTableMappings::tableOf).distinct().filter(key -> !sources.containsKey(key)).toList();
        for (var batch : batches(missing)) {
            batch.forEach(key -> sources.put(key, new LinkedHashSet<>()));
            var rows = jdbc.queryForList("SELECT source_table,target_table FROM " + mappings
                    + " WHERE target_table IN (:ids) LIMIT :cap", Map.of("ids", batch, "cap", limit + 1));
            check(rows.size());
            for (var row : rows) {
                sources.get(row.get("target_table")).add((String) row.get("source_table"));
            }
        }
        Set<String> candidates = new LinkedHashSet<>(ids);
        for (String id : ids) {
            if (!id.startsWith("constant:")) {
                for (String source : sources.get(tableOf(id))) {
                    candidates.add(rebase(id, source));
                }
            }
        }
        check(candidates.size());
        prepare(candidates);
        readExistence(candidates);
        var wanted = Set.copyOf(ids);
        candidates.removeIf(id -> !existing.get(id) || !wanted.contains(canonical(id)));
        return candidates;
    }

    private void readExistence(Collection<String> ids) {
        var keys = ids.stream().distinct().filter(key -> !existing.containsKey(key)).toList();
        for (var batch : batches(keys)) {
            batch.forEach(key -> existing.put(key, false));
            jdbc.queryForList("SELECT id FROM " + entities + " WHERE id IN (:ids)", Map.of("ids", batch), String.class)
                    .forEach(key -> existing.put(key, true));
        }
    }

    private void check(int size) {
        if (size > limit) {
            throw new LineageReadLimitException("本次映射读取超过行数上限");
        }
    }

    static List<List<String>> batches(Collection<String> ids) {
        var keys = List.copyOf(ids);
        var result = new ArrayList<List<String>>();
        for (int offset = 0; offset < keys.size(); offset += 200) {
            result.add(keys.subList(offset, Math.min(keys.size(), offset + 200)));
        }
        return result;
    }
}
