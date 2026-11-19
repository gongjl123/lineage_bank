package com.icbc.val.app.api.impl.lineage;

/** 内部零起始偏移及页大小；上限由具体查询校验。 */
public record LineagePageRequestDO(int offset, int limit) {}
