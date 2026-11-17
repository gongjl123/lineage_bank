package com.icbc.val.infrastructure.entity;

/** 导入比较中的记录 ID 与详情；指纹查询时 detail 为数据库计算的摘要。 */
public record LineageImportDetailEntity(String id, String detail) { }
