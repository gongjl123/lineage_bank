package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 关联表查询响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageAssociatedTablesDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("distance_basis") String distanceBasis,
        @com.fasterxml.jackson.annotation.JsonAlias("excludes_root") Boolean excludesRoot,
        List<LineageNodeDTO> items,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_rule") String mappingRule,
        List<String> reasons,
        String root,
        String scope,
        LineageAssociatedTablesSummaryDTO summary,
        Long total,
        Boolean truncated
) { }
