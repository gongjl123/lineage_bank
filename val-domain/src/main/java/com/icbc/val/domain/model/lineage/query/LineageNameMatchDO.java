package com.icbc.val.domain.model.lineage.query;

/** 中文目录搜索条件；保留应用/schema/表/字段边界，不依赖节点 ID 是否含 catalog。 */
public record LineageNameMatchDO(String application, String schema, String table, String column) { }
