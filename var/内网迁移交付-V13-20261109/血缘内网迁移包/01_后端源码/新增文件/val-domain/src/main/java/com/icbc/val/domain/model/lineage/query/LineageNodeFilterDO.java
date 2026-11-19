package com.icbc.val.domain.model.lineage.query;

/** 节点搜索条件；原始视图与映射视图分别保留原有匹配语义。 */
public record LineageNodeFilterDO(
        String query, String kind, String namespace, String status, String parentId) {}
