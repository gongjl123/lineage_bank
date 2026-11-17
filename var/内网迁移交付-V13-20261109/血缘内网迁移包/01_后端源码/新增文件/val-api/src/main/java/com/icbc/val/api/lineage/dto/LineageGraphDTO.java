package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 血缘图查询响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageGraphDTO(
        Boolean approximation,
        List<String> boundary,
        @com.fasterxml.jackson.annotation.JsonAlias("business_propagated") Boolean businessPropagated,
        @com.fasterxml.jackson.annotation.JsonAlias("business_scope") String businessScope,
        @com.fasterxml.jackson.annotation.JsonAlias("business_summary") LineageBusinessTagDTO businessSummary,
        @com.fasterxml.jackson.annotation.JsonAlias("business_tag") String businessTag,
        Long depth,
        String direction,
        @com.fasterxml.jackson.annotation.JsonAlias("edge_scope") String edgeScope,
        List<LineageEdgeDTO> edges,
        String level,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_rule") String mappingRule,
        List<LineageNodeDTO> nodes,
        List<String> reasons,
        String root,
        String scope,
        @com.fasterxml.jackson.annotation.JsonAlias("table_self_edges_hidden") Boolean tableSelfEdgesHidden,
        @com.fasterxml.jackson.annotation.JsonAlias("total_edges") Long totalEdges,
        Boolean truncated,
        @com.fasterxml.jackson.annotation.JsonAlias("value_lineage") Boolean valueLineage
) { }
