package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** SQL 取值血缘分析响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageSqlAnalysisDTO(
        @JsonProperty("dialect") String dialect,
        @JsonProperty("reason") String reason,
        @com.fasterxml.jackson.annotation.JsonAlias("requires_review") Boolean requiresReview,
        @JsonProperty("status") String status,
        @com.fasterxml.jackson.annotation.JsonAlias("supplies_target_value") Boolean suppliesTargetValue
) { }
