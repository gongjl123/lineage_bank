package com.icbc.val.infrastructure.entity;

/** 查询投影的比较行；大文本可由数据库摘要代替，避免反复传输。 */
public record LineageImportRecordEntity(String id, String viewName, String kind, int ordinal,
        String source, String target, String sourceParent, String targetParent, String code,
        String severity, String searchText, String detail, String contentId) { }
