package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper;
import java.util.*;

final class LiveDqcLookup {
    private static final Set<String> OPAQUE = Set.of("logic", "transform_logic", "metadata", "name_dictionary_basis", "mapping_basis", "content");
    private final LineageDqcMetadataMapper mapper;
    private final String prefix;
    private final int rowLimit;

    LiveDqcLookup(LineageDqcMetadataMapper mapper, String schema, int limit) {
        if (!schema.isEmpty() && !schema.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("DQC schema 名称无效");
        }
        this.mapper = mapper;
        this.prefix = schema.isEmpty() ? "" : '"' + schema + "\".";
        this.rowLimit = limit;
    }

    Map<String,Object> display(Map<String,Object> value) {
        Set<String> names = new TreeSet<>();
        Set<String> fields = new TreeSet<>();
        collect(value, names, fields);
        if (names.isEmpty()) {
            return value;
        }
        return catalog(names, fields).decorateResult(value);
    }

    List<com.icbc.val.domain.model.lineage.query.LineageNameMatchDO> search(com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO query) {
        if (query.text().isEmpty()) {
            return List.of();
        }
        var names = mapper.searchTables(prefix, query.pattern(), rowLimit + 1);
        checkLimit(names.size());
        var fields = mapper.searchColumns(prefix, query.pattern(), rowLimit + 1);
        checkLimit(fields.size());
        return catalog(names, fields).rawSearchScope(query.text());
    }

    private DqcMetadataCatalog catalog(Collection<String> names, Collection<String> fields) {
        var tables = new ArrayList<DqcTable>();
        for (var batch : batches(names)) {
            for (var row : mapper.lookupTables(prefix, batch, rowLimit - tables.size() + 1)) {
                tables.add(new DqcTable(row.id(), row.belongApp(), row.dbSchema(), row.tableEnName(),
                        row.tableCnName(), row.tableVersion(), row.isUse()));
            }
            checkLimit(tables.size());
        }
        var columns = new ArrayList<DqcColumn>();
        for (var tableIds : batches(tables.stream().map(DqcTable::id).toList())) {
            for (var fieldNames : batches(fields)) {
                int remaining = rowLimit - tables.size() - columns.size();
                for (var row : mapper.lookupColumns(prefix, tableIds, fieldNames, remaining + 1)) {
                    columns.add(new DqcColumn(row.id(), row.tableId(), row.columnEnName(), row.columnCnName(), row.columnVersion()));
                }
                checkLimit(tables.size() + columns.size());
            }
        }
        return new DqcMetadataCatalog(true, tables, columns);
    }

    private void checkLimit(int count) {
        if (count > rowLimit) {
            throw new LineageReadLimitException("本次 DQC 读取超过行数上限，请缩小查询范围");
        }
    }

    private List<List<String>> batches(Collection<String> input) {
        var values = List.copyOf(input);
        var result = new ArrayList<List<String>>();
        for (int offset = 0; offset < values.size(); offset += 200) {
            result.add(values.subList(offset, Math.min(values.size(), offset + 200)));
        }
        return result;
    }

    private void collect(Object value, Set<String> names, Set<String> fields) {
        if (value instanceof Collection<?> items) {
            for (var item : items) {
                collect(item, names, fields);
            }
        } else if (value instanceof Map<?,?> row) {
            for (String key : List.of("id", "source", "target")) {
                if (row.get(key) instanceof String id && (id.startsWith("table:@") || id.startsWith("column:@"))) {
                    var ref = QualifiedReference.parse(ScopedReference.plain(id.substring(id.indexOf(':') + 1)));
                    addName(names, ref.table());
                    if (!ref.column().isEmpty()) {
                        addName(fields, ref.column());
                    }
                }
            }
            row.forEach((key, item) -> {
                if (!OPAQUE.contains(key)) {
                    collect(item, names, fields);
                }
            });
        }
    }

    private void addName(Set<String> names, String value) {
        String name = value.toUpperCase(Locale.ROOT);
        names.add(name);
        names.add('"' + name.replace("\"", "\"\"") + '"');
        names.add("[" + name.replace("]", "]]" ) + "]");
        names.add("`" + name.replace("`", "``") + "`");
    }
}
