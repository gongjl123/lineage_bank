package com.icbc.val.infrastructure.entity;

public record LineageDocumentContentEntity(String id, String line, String filename, String hash,
        java.sql.Timestamp updatedAt, byte[] data, String issues) { }
