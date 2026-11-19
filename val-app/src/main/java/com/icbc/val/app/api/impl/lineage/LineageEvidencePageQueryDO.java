package com.icbc.val.app.api.impl.lineage;

/** 加工依据的节点、关系和分页筛选条件。 */
public record LineageEvidencePageQueryDO(
        String id, String source, String target, int offset, int limit, String query) {}
