package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(MockitoJUnitRunner.class)
public class AssessmentReuseIntegrationTest {
    private LineageDocumentDO document(String id, boolean extraSource) {
        List<LineageSource> sources = new ArrayList<>();
        sources.add(LineageSource.column("S.B::X", "p"));
        if (extraSource) {
            sources.add(LineageSource.column("S.C::X", "p"));
        }
        return new LineageDocumentDO(
                "1",
                id,
                "a.sql",
                List.of(
                        new Derivation(
                                "S.A::X",
                                sources,
                                Map.of("p", Map.of("expression", "B.X")),
                                Map.of())),
                Map.of());
    }

    private static final class InvariantDecider implements ValueLineageDecider {
        int calls;

        @Override
        public boolean canReuseAssessmentForProjection() {
            return true;
        }

        @Override
        public boolean suppliesTargetValue(Map<String, Object> relation) {
            return true;
        }

        @Override
        public List<ValueLineageDecision> assessDerivation(
                List<Map<String, Object>> rows, Map<String, Map<String, Object>> logic) {
            calls++;
            return rows.stream()
                    .map(
                            r ->
                                    new ValueLineageDecision(
                                            true,
                                            "fallback",
                                            "review",
                                            "test",
                                            Map.of("type", "kept")))
                    .toList();
        }
    }

    @Test
    public void testOptedInProjectionReusesDecisionsWithoutLosingReviewOrCorrections() {
        InvariantDecider decider = new InvariantDecider();
        LineageGraph raw = new LineageGraph(List.of(document("one", false)), List.of(), decider);
        MappedLineageGraph mapped =
                new MappedLineageGraph(
                        raw,
                        new TableNameMapper(Map.of("S.A", "S.B"), Map.of(), "", "", "seed", null),
                        NameDictionary.empty());
        Assert.assertEquals(1, decider.calls);
        var before = raw.relationRecordsForStorage().get(0);
        var after = mapped.projectedGraph().relationRecordsForStorage().get(0);
        Assert.assertSame(before.get("sql_analysis"), after.get("sql_analysis"));
        Assert.assertEquals(
                before.get("value_lineage_correction"), after.get("value_lineage_correction"));
        Assert.assertTrue(mapped.projectedGraph().valueEdge("column:S.B::X", "column:S.B::X"));
        Assert.assertTrue(
                mapped.issues().stream().anyMatch(i -> i.code().equals("SQL_ANALYSIS_FALLBACK")));
        Assert.assertFalse(raw.relationSuppliesValue(-1));
        Assert.assertFalse(raw.relationSuppliesValue(999));
    }

    @Test
    public void testProjectionSensitiveCustomDeciderKeepsItsOwnAssessment() {
        AtomicInteger calls = new AtomicInteger();
        ValueLineageDecider decider =
                r -> {
                    calls.incrementAndGet();
                    return r.get("target").equals("column:S.A::X");
                };
        LineageGraph raw = new LineageGraph(List.of(document("one", false)), List.of(), decider);
        MappedLineageGraph mapped =
                new MappedLineageGraph(
                        raw,
                        new TableNameMapper(Map.of("S.A", "S.B"), Map.of(), "", "", "seed", null),
                        NameDictionary.empty());
        Assert.assertEquals(2, calls.get());
        Assert.assertTrue(raw.valueEdge("column:S.B::X", "column:S.A::X"));
        Assert.assertFalse(mapped.projectedGraph().valueEdge("column:S.B::X", "column:S.B::X"));
    }

    @Test
    public void testDifferentInputsOrDifferentDeciderCannotReuseUnrelatedResults() {
        InvariantDecider decider = new InvariantDecider();
        LineageGraph raw = new LineageGraph(List.of(document("one", false)), List.of(), decider);
        new LineageGraph(
                List.of(document("two", false)),
                List.of(),
                decider,
                LineageGraph.ColumnProjection::identity,
                raw);
        Assert.assertEquals(2, decider.calls);
        new LineageGraph(
                List.of(document("one", true)),
                List.of(),
                decider,
                LineageGraph.ColumnProjection::identity,
                raw);
        Assert.assertEquals(3, decider.calls);
        LineageDocumentDO changed =
                new LineageDocumentDO(
                        "1",
                        "one",
                        "changed.sql",
                        List.of(
                                new Derivation(
                                        "S.A::X",
                                        List.of(LineageSource.column("S.B::X", "p")),
                                        Map.of("p", Map.of("expression", "B.X+1")),
                                        Map.of())),
                        Map.of());
        new LineageGraph(
                List.of(changed), List.of(), decider, LineageGraph.ColumnProjection::identity, raw);
        Assert.assertEquals(4, decider.calls);
        InvariantDecider other = new InvariantDecider();
        new LineageGraph(
                List.of(document("one", false)),
                List.of(),
                other,
                LineageGraph.ColumnProjection::identity,
                raw);
        Assert.assertEquals(1, other.calls);
        Assert.assertEquals(4, decider.calls);
    }
}
