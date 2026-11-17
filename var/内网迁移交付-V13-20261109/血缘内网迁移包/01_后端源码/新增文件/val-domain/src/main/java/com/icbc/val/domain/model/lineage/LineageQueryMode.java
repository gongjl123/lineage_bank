package com.icbc.val.domain.model.lineage;

import java.util.Locale;

/** 查询运行方式：SNAPSHOT 常驻不可变图，ON_DEMAND 按请求从已发布投影读取。 */
public enum LineageQueryMode {
    SNAPSHOT, ON_DEMAND;
    public static LineageQueryMode parse(String value) {
        return switch(value==null ? "" : value.strip().toLowerCase(Locale.ROOT)) {
            case "snapshot" -> SNAPSHOT;
            case "on-demand" -> ON_DEMAND;
            default -> throw new IllegalArgumentException("lineage.query.mode 必须为 snapshot 或 on-demand");
        };
    }
}
