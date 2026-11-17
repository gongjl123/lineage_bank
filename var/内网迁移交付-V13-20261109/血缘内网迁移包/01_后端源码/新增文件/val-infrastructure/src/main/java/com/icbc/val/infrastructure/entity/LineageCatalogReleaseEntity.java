package com.icbc.val.infrastructure.entity;

public record LineageCatalogReleaseEntity(long version, String note, java.sql.Timestamp createdAt, String summary,
                                         String payload, java.sql.Timestamp mappingInitializedAt) { }
