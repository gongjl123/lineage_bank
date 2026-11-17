package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 业务标签来源响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessLabelSourceDTO(
        @JsonProperty("document") String document,
        @JsonProperty("path") String path,
        @JsonProperty("target") String target
) { }
