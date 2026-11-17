package com.icbc.val.api.lineage.param;

/** 资产业务标识：tableEnName 必填；nodeId 用于从已经返回的同名候选中指定目标表。 */
public record AssetLineageTableParam(String tableEnName, String belongApp, String dbSchema, String nodeId, String view) { }
