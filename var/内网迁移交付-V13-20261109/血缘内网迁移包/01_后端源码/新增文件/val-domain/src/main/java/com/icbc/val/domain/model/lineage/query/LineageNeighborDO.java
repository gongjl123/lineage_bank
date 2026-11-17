package com.icbc.val.domain.model.lineage.query;

/** 方向始终为来源到目标，重复依据归并计数。 */
public record LineageNeighborDO(String source, String target, long evidenceCount) { }
