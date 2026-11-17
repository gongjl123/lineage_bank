package com.icbc.val.infrastructure.entity;

/** 数据库聚合结果；计数不受局部图展示深度影响。 */
public record LineageNodeMetricsEntity(String id, long upstream, long downstream,
                                      long fields, long selfReferences, boolean multiNodeCycle) { }
