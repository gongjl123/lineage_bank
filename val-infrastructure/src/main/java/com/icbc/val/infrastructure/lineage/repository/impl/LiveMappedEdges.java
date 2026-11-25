package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

final class LiveMappedEdges {
    private final LiveTableMappings mappings;
    private final NamedParameterJdbcTemplate jdbc;
    private final Function<String,String> table;
    private final boolean sqlite;
    private final int limit;
    private final Map<List<String>,Map<String,Object>> metadata = new HashMap<>();

    LiveMappedEdges(LiveTableMappings mappings, NamedParameterJdbcTemplate jdbc,
            Function<String,String> table, boolean sqlite, int limit) {
        this.mappings = mappings;
        this.jdbc = jdbc;
        this.table = table;
        this.sqlite = sqlite;
        this.limit = limit;
    }

    Map<String,Object> metadata(String source, String target) {
        return metadata.get(List.of(source, target));
    }

    LineageReadPageDO<LineageNeighborDO> read(LineageNeighborQueryDO query) {
        Set<String> physical = mappings.physical(query.ids());
        Map<List<String>,Totals> groups = new LinkedHashMap<>();
        for (var batch : LiveTableMappings.batches(physical)) {
            if (!"upstream".equals(query.direction())) {
                aggregate(query, batch, "source", groups);
            }
            if (!"downstream".equals(query.direction())) {
                aggregate(query, batch, "target", groups);
            }
        }
        var rows = new ArrayList<LineageNeighborDO>();
        groups.forEach((pair, sums) -> {
            if (!query.valueOnly() || sums.value) {
                rows.add(new LineageNeighborDO(pair.get(0), pair.get(1), sums.count));
                metadata.put(pair, Map.of("mapping_evidence_count", sums.changed, "business_lines", List.copyOf(sums.lines)));
            }
        });
        rows.sort(Comparator.comparing(LineageNeighborDO::source).thenComparing(LineageNeighborDO::target));
        return new LineageReadPageDO<>(rows.size(), query.offset(), rows.stream().skip(query.offset()).limit(query.limit()).toList());
    }

    private void aggregate(LineageNeighborQueryDO query, List<String> batch, String side, Map<List<String>,Totals> groups) {
        boolean tables = "table".equals(query.level());
        String sql = tables ? tableRows(side) : fieldRows(side, query.valueOnly());
        var rows = jdbc.queryForList(sql, Map.of("keys", batch, "cap", limit + 1));
        if (rows.size() > limit) {
            throw new LineageReadLimitException("本次映射邻接读取超过行数上限");
        }
        var endpoints = new TreeSet<String>();
        for (var row : rows) {
            endpoints.add((String) row.get("source"));
            endpoints.add((String) row.get("target"));
        }
        mappings.prepare(endpoints);
        for (var row : rows) {
            String rawSource = (String) row.get("source");
            String rawTarget = (String) row.get("target");
            String source = mappings.canonical(rawSource);
            String target = mappings.canonical(rawTarget);
            boolean seen = "both".equals(query.direction()) && "target".equals(side) && query.ids().contains(source);
            if (seen || (!query.includeSelf() && source.equals(target)) || (!query.includeConstants() && source.startsWith("constant:"))) {
                continue;
            }
            var sums = groups.computeIfAbsent(List.of(source, target), key -> new Totals());
            long count = ((Number) row.get("qty")).longValue();
            sums.count += count;
            if (!LiveTableMappings.tableOf(rawSource).equals(mappings.targetTable(rawSource))
                    || !LiveTableMappings.tableOf(rawTarget).equals(mappings.targetTable(rawTarget))) {
                sums.changed += count;
            }
            sums.value |= ((Number) row.get("supplied")).intValue() != 0;
            String line = (String) row.get("line");
            if (line != null && !line.isBlank()) {
                sums.lines.add(line);
            }
        }
    }

    private String tableRows(String side) {
        String focus = "source".equals(side) ? "s" : "t";
        return "SELECT s.parent_id AS source,t.parent_id AS target,d.line,COUNT(*) AS qty,1 AS supplied FROM "
                + table.apply("relations") + " r JOIN " + table.apply("entities") + " s ON s.id=r.source JOIN "
                + table.apply("entities") + " t ON t.id=r.target JOIN " + table.apply("documents") + " d ON d.id=r.document_id "
                + "WHERE " + focus + ".parent_id IN (:keys) AND s.parent_id IS NOT NULL AND t.parent_id IS NOT NULL "
                + "GROUP BY s.parent_id,t.parent_id,d.line LIMIT :cap";
    }

    private String fieldRows(String side, boolean valueOnly) {
        String supplied = "1";
        if (valueOnly) {
            supplied = sqlite ? "MAX(CASE WHEN json_extract(r.detail,'$.sql_analysis.supplies_target_value')=1 THEN 1 ELSE 0 END)"
                    : "MAX(CASE WHEN CAST(r.detail AS json)->'sql_analysis'->>'supplies_target_value'='true' THEN 1 ELSE 0 END)";
        }
        return "SELECT r.source,r.target,d.line,COUNT(*) AS qty," + supplied + " AS supplied FROM "
                + table.apply("relations") + " r JOIN " + table.apply("documents") + " d ON d.id=r.document_id "
                + "WHERE r." + side + " IN (:keys) GROUP BY r.source,r.target,d.line LIMIT :cap";
    }

    private static final class Totals {
        private long count;
        private long changed;
        private boolean value;
        private final Set<String> lines = new TreeSet<>();
    }
}
