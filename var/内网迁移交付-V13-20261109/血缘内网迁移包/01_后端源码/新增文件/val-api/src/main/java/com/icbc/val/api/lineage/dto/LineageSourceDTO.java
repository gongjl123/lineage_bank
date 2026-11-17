package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 字段来源响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageSourceDTO(
        @JsonProperty("kind") String kind,
        @JsonProperty("path") String path,
        @JsonInclude(JsonInclude.Include.ALWAYS) @JsonProperty("ref") String ref,
        @JsonInclude(JsonInclude.Include.ALWAYS) @JsonProperty("value") String value
) { }
