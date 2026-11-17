package com.icbc.val.infrastructure.entity;

public record LineageDocumentManifestEntity(String id, String line, String filename, String hash,
        java.sql.Timestamp updatedAt, String application, String importSchema, String scriptName,
        long derivations, long issues) { }
