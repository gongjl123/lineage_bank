package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import com.icbc.val.domain.model.lineage.query.LineageNameMatchDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.domain.model.lineage.query.LineageReadPageDO;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

final class LiveMappedSearch {
    private final NamedParameterJdbcTemplate jdbc;
    private final boolean sqlite;
    private final Function<String,String> table;

    LiveMappedSearch(NamedParameterJdbcTemplate jdbc, Function<String,String> table, boolean sqlite) {
        this.jdbc = jdbc;
        this.sqlite = sqlite;
        this.table = table;
    }

    private String field(String name) {
        return sqlite ? "json_extract(e.detail,'$." + name + "')" : "(CAST(e.detail AS json)->>'" + name + "')";
    }

    private String current() {
        String candidate = "'column:' || m.target_table || substr(e.id,length(e.parent_id)+3)";
        return "WITH current_ids AS (SELECT e.*,CASE WHEN m.source_table IS NULL THEN e.id "
                + "WHEN e.type='table' THEN 'table:' || m.target_table WHEN target.id IS NOT NULL THEN target.id ELSE e.id END AS canonical, "
                + "CASE WHEN m.source_table IS NOT NULL AND e.type='column' THEN 'table:' || m.target_table ELSE e.parent_id END AS parent "
                + "FROM " + table.apply("entities") + " e LEFT JOIN " + table.apply("fsis_table_mappings")
                + " m ON m.source_table=substr(COALESCE(e.parent_id,e.id),7) AND e.type IN ('table','column') "
                + "LEFT JOIN " + table.apply("entities") + " target ON e.type='column' AND target.id=" + candidate + ") ";
    }

    LineageReadPageDO<String> search(LineageNodeSearchDO query, String parent, String tag, List<LineageNameMatchDO> names) {
        var params = new HashMap<String,Object>();
        var conditions = new ArrayList<String>();
        if (!query.kind().equals("all")) {
            conditions.add("e.type=:kind");
            params.put("kind", query.kind());
        }
        if (!parent.isEmpty()) {
            conditions.add("e.parent=:parent");
            params.put("parent", parent);
        }
        if (!query.selectedId().isEmpty()) {
            conditions.add("e.canonical=:selected");
            params.put("selected", query.selectedId());
        }
        if (!tag.isEmpty()) {
            conditions.add("EXISTS (SELECT 1 FROM " + table.apply("query_records") + " b WHERE b.view_name='raw' AND b.kind='BUSINESS_NODE' AND b.code=:tag AND b.target=e.id)");
            params.put("tag", tag);
        }
        if (!query.line().isEmpty()) {
            String members = sqlite ? "json_each(e.detail,'$.defined_lines')" : "json_array_elements_text(CAST(e.detail AS json)->'defined_lines')";
            conditions.add("EXISTS (SELECT 1 FROM " + members + " member WHERE " + (sqlite ? "member.value" : "member") + "=:line)");
            params.put("line", query.line());
        }
        if (!query.namespace().isEmpty()) {
            params.put("namespace", query.namespace());
            conditions.add(field("namespace") + "=:namespace");
        }
        if (!query.name().isEmpty()) {
            identity(query, conditions, params);
        }
        if (!query.text().isEmpty()) {
            var matches = new ArrayList<String>();
            matches.add("UPPER(e.canonical) LIKE :pattern ESCAPE '!'");
            matches.add("UPPER(e.id) LIKE :pattern ESCAPE '!'");
            params.put("pattern", query.pattern());
            for (var name : names) {
                String key = "match" + matches.size();
                String app = escape(ScopedReference.encode(name.application(), ""));
                String ref = escape(name.schema() + "." + name.table());
                String column = name.column().isEmpty() ? "" : "::" + escape(name.column());
                String id = "substr(e.canonical,length(e.type)+2)";
                var alternatives = new ArrayList<String>();
                for (String prefix : List.of(app, app + "%.")) {
                    for (String suffix : name.column().isEmpty() ? List.of("", "::%") : List.of(column)) {
                        String bind = key + "_" + alternatives.size();
                        alternatives.add(id + " LIKE :" + bind + " ESCAPE '!'");
                        params.put(bind, prefix + ref + suffix);
                    }
                }
                matches.add("(" + String.join(" OR ", alternatives) + ")");
            }
            conditions.add("(" + String.join(" OR ", matches) + ")");
        }
        String select = "SELECT e.canonical FROM current_ids e";
        if (!conditions.isEmpty()) {
            select += " WHERE " + String.join(" AND ", conditions);
        }
        select += " GROUP BY e.canonical";
        if (!query.status().equals("all")) {
            String truth = sqlite ? "1" : "'true'";
            select += " HAVING MAX(CASE WHEN " + field("defined") + "=" + truth + " THEN 1 ELSE 0 END)=:defined";
            params.put("defined", query.status().equals("defined") ? 1 : 0);
        }
        String cte = current();
        long count = jdbc.queryForObject(cte + "SELECT COUNT(*) FROM (" + select + ") results", params, Long.class);
        params.put("offset", query.offset());
        params.put("limit", query.limit());
        String order = sqlite ? "" : " COLLATE \"C\"";
        var ids = jdbc.queryForList(cte + select + " ORDER BY e.canonical" + order + " LIMIT :limit OFFSET :offset", params, String.class);
        return new LineageReadPageDO<>(count, query.offset(), ids);
    }

    private void identity(LineageNodeSearchDO query, List<String> conditions, Map<String,Object> params) {
        params.put("name", query.name());
        if (!query.kind().equals("table")) {
            conditions.add(field("name") + "=:name");
            return;
        }
        var raw = new ArrayList<String>();
        raw.add(field("name") + "=:name");
        String suffix = escape(query.name());
        if (!query.schema().isEmpty()) {
            raw.add("(" + field("schema") + "=:schema OR " + field("namespace") + "=:schema OR " + field("namespace") + " LIKE :schemaSuffix ESCAPE '!')");
            params.put("schema", query.schema());
            params.put("schemaSuffix", "%." + escape(query.schema()));
            suffix = escape(query.schema()) + "." + suffix;
        }
        var target = new ArrayList<String>();
        target.add("(e.canonical LIKE :endName ESCAPE '!' OR e.canonical LIKE :bare ESCAPE '!' OR e.canonical LIKE :scoped ESCAPE '!')");
        params.put("endName", "%." + suffix);
        params.put("bare", "table:" + suffix);
        params.put("scoped", "table:@%@" + suffix);
        if (!query.application().isEmpty()) {
            raw.add("UPPER(" + field("application") + ")=:application");
            params.put("application", query.application());
            target.add("UPPER(e.canonical) LIKE :appPrefix ESCAPE '!'");
            params.put("appPrefix", "TABLE:" + escape(ScopedReference.encode(query.application(), "")) + "%");
        }
        conditions.add("((" + String.join(" AND ",raw) + ") OR (" + String.join(" AND ",target) + "))");
    }

    private String escape(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    long relatedFields(String parent) {
        return jdbc.queryForObject(current() + "SELECT COUNT(DISTINCT e.canonical) FROM current_ids e WHERE e.parent=:parent AND "
                + "(EXISTS (SELECT 1 FROM " + table.apply("relations") + " r WHERE r.source=e.id) OR EXISTS (SELECT 1 FROM "
                + table.apply("relations") + " r WHERE r.target=e.id))", Map.of("parent", parent), Long.class);
    }
}
