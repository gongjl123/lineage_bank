package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 业务标签取值响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessLabelDTO(
        @JsonProperty("conditions") List<String> conditions,
        @JsonProperty("evidence") List<LineageBusinessLabelSourceDTO> evidence,
        @JsonProperty("name") String name
) { }
