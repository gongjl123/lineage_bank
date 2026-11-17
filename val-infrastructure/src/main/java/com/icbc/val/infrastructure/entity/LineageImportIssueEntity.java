package com.icbc.val.infrastructure.entity;

/** 已持久化的数据提示，供导入时按内容比较。 */
public record LineageImportIssueEntity(String id, String code, String severity, String documentId,
        String location, String message, String data) { }
