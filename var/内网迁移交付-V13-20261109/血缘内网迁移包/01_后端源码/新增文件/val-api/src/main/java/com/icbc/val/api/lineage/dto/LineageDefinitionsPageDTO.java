package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.icbc.val.common.PlainPage;

/** 字段定义分页响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDefinitionsPageDTO(
        PlainPage<LineageDefinitionDTO> page,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        String query,
        @com.fasterxml.jackson.annotation.JsonAlias("unfiltered_total") Long unfilteredTotal
) {
}
