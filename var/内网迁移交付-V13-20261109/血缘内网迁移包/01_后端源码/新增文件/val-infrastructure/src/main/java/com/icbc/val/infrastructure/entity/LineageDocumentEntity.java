package com.icbc.val.infrastructure.entity;

public record LineageDocumentEntity(String id, String line, String filename, String hash, String originalKey, String normalizedKey, String issues, java.sql.Timestamp updatedAt, String application, String importSchema, String identityVersion) { }
