package com.icbc.val.domain.model.lineage;

/** 记录当前阶段实际完成的工作量；total 为零表示该阶段无法计算确定百分比。 */
public record ImportProgress(String phase, long completed, long total, String filename, String message) { }
