package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 血缘图查询响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageGraphDTO(
        Boolean approximation,
        List<String> boundary,
        @JsonAlias("business_propagated") Boolean businessPropagated,
        @JsonAlias("business_scope") String businessScope,
        @JsonAlias("business_summary") LineageBusinessTagDTO businessSummary,
        @JsonAlias("business_tag") String businessTag,
        Long depth,
        String direction,
        @JsonAlias("edge_scope") String edgeScope,
        List<LineageEdgeDTO> edges,
        String level,
        @JsonAlias("lineage_view") String lineageView,
        @JsonAlias("mapping_rule") String mappingRule,
        List<LineageNodeDTO> nodes,
        List<String> reasons,
        String root,
        String scope,
        @JsonAlias("table_self_edges_hidden") Boolean tableSelfEdgesHidden,
        @JsonAlias("total_edges") Long totalEdges,
        Boolean truncated,
        @JsonAlias("value_lineage") Boolean valueLineage
) { }
