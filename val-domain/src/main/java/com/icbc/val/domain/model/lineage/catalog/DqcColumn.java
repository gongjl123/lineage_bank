package com.icbc.val.domain.model.lineage.catalog;

/** 序列化边界将 ID 保留为字符串，避免浏览器解析 bigint 时丢失精度。 */
public record DqcColumn(String id, String tableId, String englishName, String chineseName, String version) { }
