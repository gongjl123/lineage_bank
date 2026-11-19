package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 遍历时只读取选中的邻接关系；业务判定依据已在完整发布版本上预先计算。 */
public final class LineageReadBusinessGraph {
    private final LineageReadRepository.ReadSession session;
    private final LineageBusinessQueryDO context;

    public LineageReadBusinessGraph(
            LineageReadRepository.ReadSession session, LineageBusinessQueryDO context) {
        this.session = session;
        this.context = context;
    }

    public Map<String, Object> field(
            String direction, int depth, int maxNodes, boolean constants, int maxEdges) {
        var data =
                new LineageReadGraph(session, false)
                        .subgraph(
                                context.root(),
                                direction,
                                depth,
                                maxNodes,
                                constants,
                                maxEdges,
                                null);
        var summary = session.businessSummary();
        var plan = session.businessPlan();
        List<?> constrained = (List<?>) plan.getOrDefault("constrained_targets", List.of());
        String status = (String) plan.getOrDefault("status", "fallback");
String reason = (String) plan.getOrDefault("reason", "");

        List<?> proofs = (List<?>) plan.getOrDefault("proofs", List.of());
        if (direction.equals("downstream")) {
            status = "not_applicable";
            reason = "下游按普通字段引用展示";
            constrained = List.of();
            proofs = List.of();
        } else if (context.scopeMode().equals("legacy")) {
            status = "legacy";
            reason = "保留原有跨层上下文";
            constrained = List.of();
            proofs = List.of();
        }
        data.put("business_tag", context.tag());
        data.put(
                "business_scope",
                direction.equals("upstream")
                        ? "selected_field_business_upstream"
                        : "selected_field_business_lineage");
        data.put("business_summary", summary);
        data.put(
                "deeper_upstream_scope",
                constrained.isEmpty()
                        ? "complete_lineage_of_selected_sources"
                        : "proven_source_branches_then_context");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("mode", context.scopeMode());
        filter.put("status", status);
        filter.put("reason", reason);
        filter.put("constrained_targets", constrained);
        filter.put("proofs", proofs);
        filter.put("max_proven_hops", constrained.isEmpty() ? 0 : 2);
        data.put("business_filter", filter);
        data.put("downstream_scope", "all_field_references_unfiltered");
        data.put("business_propagated", false);
        boolean candidate = ((Number) summary.get("candidate_branch_count")).longValue() > 0;
        data.put("candidate_business", candidate);
        data.put("business_certainty", candidate ? "candidate" : "resolved");
        return data;
    }

    public Map<String, Object> annotate(Map<String, Object> source) {
        session.revision();
        var data = new LinkedHashMap<>(source);
        data.put("business_tag", context.tag());
        data.put("business_scope", "object_lineage_with_explicit_branch_highlights");
        data.put("business_propagated", false);
        data.put("business_summary", session.businessSummary());
        return data;
    }
}
