package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository.ReadSession;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class LineageReadBusinessGraphTest {
    private static final String ROOT = "column:S.T::ID";
    private final Session session = new Session();

    @Test
    public void testFieldUpstreamPreservesProofEvenAtDepthZero() {
        session.plan =
                Map.of(
                        "status",
                        "applied",
                        "reason",
                        "已证明",
                        "constrained_targets",
                        List.of(ROOT),
                        "proofs",
                        List.of(Map.of("target", ROOT)));
        session.summary = Map.of("candidate_branch_count", 1L);
        var result = graph("proven").field("upstream", 0, 1, false, 1);
        Map<?, ?> filter = (Map<?, ?>) result.get("business_filter");
        assertEquals("applied", filter.get("status"));
        assertEquals("已证明", filter.get("reason"));
        assertEquals(List.of(ROOT), filter.get("constrained_targets"));
        assertEquals(session.plan.get("proofs"), filter.get("proofs"));
        assertEquals(2, filter.get("max_proven_hops"));
        assertEquals("selected_field_business_upstream", result.get("business_scope"));
        assertEquals("proven_source_branches_then_context", result.get("deeper_upstream_scope"));
        assertEquals("保函", result.get("business_tag"));
        assertEquals(session.summary, result.get("business_summary"));
        assertTrue((Boolean) result.get("candidate_business"));
        assertEquals("candidate", result.get("business_certainty"));
        assertFalse((Boolean) result.get("business_propagated"));
        assertEquals(ROOT, ((Map<?, ?>) ((List<?>) result.get("nodes")).get(0)).get("id"));
    }

    @Test
    public void testFieldDownstreamAndLegacyClearProofConstraints() {
        session.plan =
                Map.of(
                        "status",
                        "applied",
                        "constrained_targets",
                        List.of(ROOT),
                        "proofs",
                        List.of("proof"));
        for (String mode : List.of("proven", "legacy")) {
            var downstream = graph(mode).field("downstream", 0, 1, false, 1);
            assertUnconstrained(downstream, "not_applicable");
            assertEquals("selected_field_business_lineage", downstream.get("business_scope"));
            assertEquals("all_field_references_unfiltered", downstream.get("downstream_scope"));
        }
        assertUnconstrained(graph("legacy").field("upstream", 0, 1, false, 1), "legacy");
        assertUnconstrained(graph("legacy").field("both", 0, 1, false, 1), "legacy");
    }

    @Test
    public void testFieldEmptyPlanDefaultsToFallbackAndResolvedCertainty() {
        var result = graph("proven").field("both", 0, 1, false, 1);
        assertUnconstrained(result, "fallback");
        assertFalse((Boolean) result.get("candidate_business"));
        assertEquals("resolved", result.get("business_certainty"));
        assertEquals("", ((Map<?, ?>) result.get("business_filter")).get("reason"));
    }

    @Test
    public void testAnnotateCopiesInputAndRequiresActiveSession() {
        var source = new LinkedHashMap<String, Object>();
        source.put("nodes", List.of("node"));
        var graph = graph("proven");
        var result = graph.annotate(source);
        assertEquals(Map.of("nodes", List.of("node")), source);
        assertEquals(source.get("nodes"), result.get("nodes"));
        assertEquals("保函", result.get("business_tag"));
        assertEquals(
                "object_lineage_with_explicit_branch_highlights", result.get("business_scope"));
        assertEquals(session.summary, result.get("business_summary"));
        assertFalse((Boolean) result.get("business_propagated"));
        session.closed = true;
        assertThrows(IllegalStateException.class, () -> graph.annotate(source));
        assertThrows(IllegalStateException.class, () -> graph.field("upstream", 0, 1, false, 1));
    }

    private LineageReadBusinessGraph graph(String mode) {
        return new LineageReadBusinessGraph(
                session,
                new LineageBusinessQueryDO(
                        "raw", ROOT, "保函", LineageBusinessQueryDO.Purpose.FIELD, mode));
    }

    private void assertUnconstrained(Map<String, Object> result, String status) {
        Map<?, ?> filter = (Map<?, ?>) result.get("business_filter");
        assertEquals(status, filter.get("status"));
        assertEquals(List.of(), filter.get("constrained_targets"));
        assertEquals(List.of(), filter.get("proofs"));
        assertEquals(0, filter.get("max_proven_hops"));
        assertEquals("complete_lineage_of_selected_sources", result.get("deeper_upstream_scope"));
    }

    private static final class Session implements ReadSession {
        private Map<String, Object> summary = Map.of("candidate_branch_count", 0L);
        private Map<String, Object> plan = Map.of();
        private boolean closed;

        @Override
        public DatabaseRevision revision() {
            if (closed) {
                throw new IllegalStateException("Read session closed");
            }
            return new DatabaseRevision("test", 1, 1, 1, "published");
        }

        @Override
        public Map<String, Object> businessSummary() {
            return summary;
        }

        @Override
        public Map<String, Object> businessPlan() {
            return plan;
        }

        @Override
        public List<LineageProjectionRecordDO> nodes(List<String> ids) {
            assertEquals(List.of(ROOT), ids);
            return List.of(
                    new LineageProjectionRecordDO(ROOT, Map.of("id", ROOT, "type", "column")));
        }

        @Override
        public LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query) {
            return new LineageReadPageDO<>(0, query.offset(), List.of());
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query) {
            throw new AssertionError("Unexpected search");
        }

        @Override
        public long relatedFieldCount(String tableId) {
            throw new AssertionError("Unexpected field count");
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> projections(
                LineageProjectionQueryDO query) {
            throw new AssertionError("Unexpected projection read");
        }
    }
}
