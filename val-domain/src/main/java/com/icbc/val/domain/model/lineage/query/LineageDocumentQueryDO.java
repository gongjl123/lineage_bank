package com.icbc.val.domain.model.lineage.query;

import java.util.Locale;

/** 文档清单的数据库筛选条件；不包含原文或 SQL 载荷。 */
public record LineageDocumentQueryDO(String line, String application, String text, int offset, int limit) {
    public LineageDocumentQueryDO {
        line = line == null ? "" : line.trim().toUpperCase(Locale.ROOT);
        application = application == null ? "" : application.trim();
        text = text == null ? "" : text.trim().toUpperCase(Locale.ROOT);
        if (offset < 0 || limit < 1 || limit > 200 || text.length() > 200 || line.length() > 200 || application.length() > 200) {
            throw new IllegalArgumentException("文档查询条件无效，请缩小查询范围");
        }
    }

    public String pattern() { return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"; }
}
