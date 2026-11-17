package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 异步任务提交回执响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageJobSubmissionDTO(
        @JsonProperty("existing") Boolean existing,
        @JsonProperty("id") String id
) { }
