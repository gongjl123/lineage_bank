package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/** SQL 分析状态统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageSqlStatisticsDTO(
        Long relations,
        @JsonAlias("requires_review") Long requiresReview,
        Map<String, Long> statuses
) { }
