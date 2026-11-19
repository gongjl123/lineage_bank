package com.icbc.val.domain.model.lineage.query;

/** 图遍历范围和输出规模；由调用入口沿用原有校验及上限处理。 */
public record LineageTraversalDO(int depth, int maxNodes, boolean includeConstants, int maxEdges) {}
