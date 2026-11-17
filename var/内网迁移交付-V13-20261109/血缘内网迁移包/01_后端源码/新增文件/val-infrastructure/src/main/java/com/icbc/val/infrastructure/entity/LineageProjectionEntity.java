package com.icbc.val.infrastructure.entity;

/** 先读取字节长度预算，预算允许后再读取 detail。 */
public record LineageProjectionEntity(String id, String detail, long bytes) { }
