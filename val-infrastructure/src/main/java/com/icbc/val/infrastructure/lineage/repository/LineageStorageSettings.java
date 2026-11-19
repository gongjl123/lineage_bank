package com.icbc.val.infrastructure.lineage.repository;

/** 存储后端、数据库命名空间、JSON 编解码器及表名前缀。 */
public record LineageStorageSettings(
        String backend,
        String schema,
        com.fasterxml.jackson.databind.ObjectMapper json,
        String tablePrefix) {
    public LineageStorageSettings(
            String backend, String schema, com.fasterxml.jackson.databind.ObjectMapper json) {
        this(backend, schema, json, "");
    }
}
