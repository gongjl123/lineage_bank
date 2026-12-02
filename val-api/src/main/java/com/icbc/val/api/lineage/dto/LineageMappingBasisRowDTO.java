package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 单条湖表映射依据响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingBasisRowDTO(
        @JsonAlias("field_status") String fieldStatus,
        @JsonProperty("sheets") List<String> sheets,
        @JsonProperty("source") String source,
        @JsonProperty("target") String target
) { }
