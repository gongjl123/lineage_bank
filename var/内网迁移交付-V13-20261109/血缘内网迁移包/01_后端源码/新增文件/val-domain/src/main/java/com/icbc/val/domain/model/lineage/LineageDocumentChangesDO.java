package com.icbc.val.domain.model.lineage;

/** 同一事务中需要更新及删除的文档集合。 */
public record LineageDocumentChangesDO(
        java.util.List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO> changedDocuments,
        java.util.List<String> removedDocuments) {}
