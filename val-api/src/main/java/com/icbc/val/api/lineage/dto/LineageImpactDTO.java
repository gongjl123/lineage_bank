package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 下游影响分析响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageImpactDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("affected_tables") List<String> affectedTables,
        Boolean approximation,
        List<String> boundary,
        Long direct,
        Long indirect,
        List<LineageNodeDTO> items,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_rule") String mappingRule,
        List<String> reasons,
        String root,
        String scope,
        Long total,
        Boolean truncated
) { }
