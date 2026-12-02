package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 两表之间的血缘路径响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageTablePathDTO(
        Boolean approximation,
        @JsonAlias("business_propagated") Boolean businessPropagated,
        @JsonAlias("business_scope") String businessScope,
        @JsonAlias("business_summary") LineageBusinessTagDTO businessSummary,
        @JsonAlias("business_tag") String businessTag,
        Long depth,
        String direction,
        List<LineageEdgeDTO> edges,
        String level,
        @JsonAlias("lineage_view") String lineageView,
        @JsonAlias("mapping_rule") String mappingRule,
        List<LineageNodeDTO> nodes,
        List<String> path,
        @JsonAlias("path_kind") String pathKind,
        @JsonAlias("path_mode") Boolean pathMode,
        List<String> reasons,
        String root,
        String scope,
        String target,
        @JsonAlias("total_edges") Long totalEdges,
        Boolean truncated
) { }
