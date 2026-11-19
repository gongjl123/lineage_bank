package com.icbc.val.domain.model.lineage.query;

/** 查询记录的分类、严重程度和检索文本。 */
public record LineageQueryRecordSearchDO(String code, String severity, String searchText) {}
