package com.icbc.val.domain.model.lineage;

/** 同一事务中需要更新及删除的文档集合。 */
public record LineageDocumentChangesDO(
        java.util.List<LineageStoredDocumentDO> changedDocuments,
        java.util.List<String> removedDocuments,
        boolean applicationReassignment) {
    public LineageDocumentChangesDO(
            java.util.List<LineageStoredDocumentDO> changedDocuments,
            java.util.List<String> removedDocuments) {
        this(changedDocuments, removedDocuments, false);
    }
}
