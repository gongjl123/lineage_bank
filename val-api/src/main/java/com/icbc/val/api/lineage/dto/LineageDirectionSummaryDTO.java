package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 指定方向的血缘统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDirectionSummaryDTO(
        Long direct,
        Long indirect,
        @JsonAlias("max_distance") Long maxDistance,
        Long total,
        Boolean truncated
) { }
