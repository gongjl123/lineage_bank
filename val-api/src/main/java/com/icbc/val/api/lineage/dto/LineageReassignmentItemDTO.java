package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 单份文档的归属更正判定响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageReassignmentItemDTO(
        @JsonAlias("dataset_id") String datasetId,
        @JsonAlias("destination_id") String destinationId,
        @JsonProperty("filename") String filename,
        @JsonAlias("from_line") String fromLine,
        @JsonProperty("hash") String hash,
        @JsonProperty("reason") String reason,
        @JsonProperty("status") String status,
        @JsonAlias("to_line") String toLine
) { }
