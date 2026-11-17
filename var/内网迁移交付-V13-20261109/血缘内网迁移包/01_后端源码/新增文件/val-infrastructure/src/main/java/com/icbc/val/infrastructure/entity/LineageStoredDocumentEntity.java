package com.icbc.val.infrastructure.entity;

/** 只承载本次准备阶段明确选中的文档，避免无上限地扫描正文。 */
public record LineageStoredDocumentEntity(String id, String line, String filename, String hash,
        java.sql.Timestamp updatedAt, byte[] original, byte[] normalized, String issues) { }
