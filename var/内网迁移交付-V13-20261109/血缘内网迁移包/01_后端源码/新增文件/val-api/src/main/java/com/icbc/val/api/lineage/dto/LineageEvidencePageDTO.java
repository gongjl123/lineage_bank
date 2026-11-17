package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.icbc.val.common.PlainPage;

/** 加工依据分页响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageEvidencePageDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("direct_downstream") Long directDownstream,
        @com.fasterxml.jackson.annotation.JsonAlias("direct_upstream") Long directUpstream,
        Long internal,
        PlainPage<LineageEvidenceDTO> page,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        String query,
        String scope,
        @com.fasterxml.jackson.annotation.JsonAlias("unfiltered_total") Long unfilteredTotal
) {
}
