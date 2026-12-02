package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 按业务标签筛选的血缘图响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessGraphDTO(
        Boolean approximation,
        List<String> boundary,
        @JsonAlias("business_certainty") String businessCertainty,
        @JsonAlias("business_filter") LineageBusinessFilterDTO businessFilter,
        @JsonAlias("business_propagated") Boolean businessPropagated,
        @JsonAlias("business_scope") String businessScope,
        @JsonAlias("business_summary") LineageBusinessTagDTO businessSummary,
        @JsonAlias("business_tag") String businessTag,
        @JsonAlias("candidate_business") Boolean candidateBusiness,
        @JsonAlias("deeper_upstream_scope") String deeperUpstreamScope,
        Long depth,
        String direction,
        @JsonAlias("downstream_scope") String downstreamScope,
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
        Boolean truncated
) { }
