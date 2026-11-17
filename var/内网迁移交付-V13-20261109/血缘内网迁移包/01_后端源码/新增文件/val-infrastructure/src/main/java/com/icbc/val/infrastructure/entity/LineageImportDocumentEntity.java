package com.icbc.val.infrastructure.entity;

/** 导入比较所需的文档及载荷键，不加载文档内容。 */
public record LineageImportDocumentEntity(String id, String originalKey, String normalizedKey) { }
