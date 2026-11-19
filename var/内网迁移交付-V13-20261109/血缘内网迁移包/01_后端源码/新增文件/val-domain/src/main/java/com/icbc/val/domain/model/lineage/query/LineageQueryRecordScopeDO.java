package com.icbc.val.domain.model.lineage.query;

/** 查询记录的来源、目标及其所属表。 */
public record LineageQueryRecordScopeDO(
        String source, String target, String sourceParent, String targetParent) {
    public LineageQueryRecordScopeDO(String source, String target, String targetParent) {
        this(source, target, null, targetParent);
    }
}
