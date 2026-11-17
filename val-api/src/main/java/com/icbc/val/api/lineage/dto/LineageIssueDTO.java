package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** 校验问题响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageIssueDTO(
        String code,
        JsonNode data,
        @JsonInclude(JsonInclude.Include.ALWAYS) String document,
        String location,
        String message,
        String severity
) { }
