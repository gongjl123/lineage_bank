package com.icbc.val.infrastructure.entity;

/** 一页查询记录及其共享展示内容。 */
public record LineageQueryDetailEntity(String id, String detail, String contentId, String sharedDetail) { }
