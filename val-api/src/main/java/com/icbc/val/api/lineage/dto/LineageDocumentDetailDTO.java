package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** 单份导入文档详情响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDocumentDetailDTO(
        @JsonProperty("content") JsonNode content,
        @JsonAlias("dataset_id") String datasetId,
        @JsonProperty("issues") List<LineageIssueDTO> issues,
        @JsonProperty("manifest") LineageDocumentDTO manifest
) { }
