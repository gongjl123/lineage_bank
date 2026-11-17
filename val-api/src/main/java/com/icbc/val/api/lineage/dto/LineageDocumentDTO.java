package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 文档清单项响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDocumentDTO(
        String application,
        String schema,
        @com.fasterxml.jackson.annotation.JsonAlias("dataset_id") String datasetId,
        Long derivations,
        String filename,
        String hash,
        Long issues,
        String line,
        @com.fasterxml.jackson.annotation.JsonAlias("script_name") String scriptName,
        @com.fasterxml.jackson.annotation.JsonAlias("updated_at") String updatedAt
) { }
