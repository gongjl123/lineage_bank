package com.icbc.val.domain.model.lineage.query;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 节点搜索和资产定位共用条件；中文匹配范围由已发布目录解析。 */
public record LineageNodeSearchDO(
        String text,
        String kind,
        String namespace,
        String schema,
        String status,
        String parentId,
        String line,
        String application,
        String name,
        String selectedId,
        List<LineageNameMatchDO> names,
        int offset,
        int limit) {
    public LineageNodeSearchDO {
        text = clean(text).toUpperCase(Locale.ROOT);
        kind = clean(kind);
        status = clean(status);
        namespace = clean(namespace);
        schema = clean(schema);
        parentId = clean(parentId);
        line = clean(line);
        application = clean(application).toUpperCase(Locale.ROOT);
        name = clean(name);
        selectedId = clean(selectedId);
        names = names == null ? List.of() : List.copyOf(names);
        if (!Set.of("all", "table", "column", "constant").contains(kind)
                || !Set.of("all", "defined", "external").contains(status)
                || offset < 0
                || limit < 1
                || limit > 200
                || text.length() > 200
                || parentId.length() > 4096
                || selectedId.length() > 4096
                || names.size() > 200) {
            throw new IllegalArgumentException("节点查询条件无效");
        }
    }

    public String pattern() {
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
