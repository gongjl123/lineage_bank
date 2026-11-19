package com.icbc.val.infrastructure.lineage.repository;

/** 单次数据库读取的行数、载荷大小及超时预算。 */
public record LineageReadLimitsDO(int maxRows, long maxBytes, int timeoutSeconds) {}
