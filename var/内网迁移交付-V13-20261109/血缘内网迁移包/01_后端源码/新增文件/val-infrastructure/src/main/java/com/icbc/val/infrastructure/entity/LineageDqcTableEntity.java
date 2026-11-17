package com.icbc.val.infrastructure.entity;

/** 血缘目录读取所需的资产表字段，包括宿主通用 Entity 尚未映射的 is_use。 */
public record LineageDqcTableEntity(String id, String belongApp, String dbSchema, String tableEnName,
        String tableCnName, String tableVersion, String isUse) { }
