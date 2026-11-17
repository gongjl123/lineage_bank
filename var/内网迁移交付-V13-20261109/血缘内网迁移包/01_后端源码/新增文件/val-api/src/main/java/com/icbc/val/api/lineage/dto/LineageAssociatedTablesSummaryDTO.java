package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 关联表统计摘要响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageAssociatedTablesSummaryDTO(
        LineageDirectionSummaryDTO downstream,
        LineageDirectionSummaryDTO upstream
) { }
