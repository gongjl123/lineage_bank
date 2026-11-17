package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 字段取值关系修正说明响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageValueCorrectionDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("intermediate_field") String intermediateField,
        @com.fasterxml.jackson.annotation.JsonAlias("intermediate_fields") List<String> intermediateFields,
        @JsonProperty("message") String message,
        @com.fasterxml.jackson.annotation.JsonAlias("projected_field") String projectedField,
        @com.fasterxml.jackson.annotation.JsonAlias("source_path") String sourcePath,
        @com.fasterxml.jackson.annotation.JsonAlias("target_field") String targetField,
        @com.fasterxml.jackson.annotation.JsonAlias("target_path") String targetPath,
        @JsonProperty("type") String type,
        @com.fasterxml.jackson.annotation.JsonAlias("via_paths") List<String> viaPaths
) { }
