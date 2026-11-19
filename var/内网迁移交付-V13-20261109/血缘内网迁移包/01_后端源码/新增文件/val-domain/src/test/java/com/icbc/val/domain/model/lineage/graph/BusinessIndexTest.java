package com.icbc.val.domain.model.lineage.graph;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class BusinessIndexTest {

    @Test
    public void testCatalogsDirectInheritedAndCandidateBusinessLabels() {
        LineageGraph graph = graph();
        BusinessIndex business = graph.business();

        Assert.assertEquals(3, business.catalog("", 0, 20, "").get("total"));
        Assert.assertEquals(1, business.catalog("票据", 0, 20, "").get("total"));
        Assert.assertEquals(0, business.catalog("missing", 0, 20, "").get("total"));
        Assert.assertEquals(0, ((List<?>) business.catalog("", 5, 20, "").get("items")).size());
        Map<String, Object> summary = business.summary("票据垫款", "");
        Assert.assertEquals(1, summary.get("field_count"));
        Assert.assertEquals(2, summary.get("branch_count"));
        Assert.assertTrue(business.matches("票据垫款", "column:BANK.T::X"));
        Assert.assertTrue(business.matches("票据垫款", "table:BANK.T"));
        Assert.assertFalse(business.matches("票据垫款", "table:BANK.A"));
        Assert.assertTrue(business.matchingNodeIds("票据垫款").contains("column:BANK.T::X"));

        List<Map<String, Object>> branches = business.records("票据垫款", "column:BANK.T::X");
        Assert.assertEquals(2, branches.size());
        Assert.assertTrue(
                branches.stream()
                        .anyMatch(item -> Boolean.TRUE.equals(item.get("business_tag_inherited"))));
        Map<String, Object> branchList = business.branchList("票据垫款", "table:BANK.T", 0, 1);
        Assert.assertEquals(2, branchList.get("total"));
        Assert.assertEquals(1, ((List<?>) branchList.get("items")).size());
        Assert.assertTrue(
                ((Number) business.nodeInfo("票据垫款", "table:BANK.T").get("business_field_count"))
                                .intValue()
                        > 0);
    }

    @Test
    public void testReportsBusinessEvidenceAndAnnotatesExistingEdges() {
        LineageGraph graph = graph();
        BusinessIndex business = graph.business();
        String source = "column:BANK.A::X";
        String target = "column:BANK.T::X";

        Assert.assertEquals(2, business.relationIndexes("票据垫款", target).size());
        Assert.assertEquals(
                2,
                graph.evidence(target, "", "", 0, 20, "", business.relationIndexes("票据垫款", target))
                        .get("total"));
        Assert.assertEquals(2, business.edgeBusinessCount("column", source, target, "票据垫款", ""));
        Assert.assertEquals(
                2,
                business.edgeBusinessBreakdown("column", source, target, "票据垫款", "")
                        .get("business_direct_count"));

        Map<String, Object> graphData = graph.subgraph(target, "upstream", 2, 20, false, 20, null);
        Assert.assertEquals(graphData, business.annotate(graphData, ""));
        Map<String, Object> annotated = business.annotate(graphData, "票据垫款");
        Assert.assertEquals("票据垫款", annotated.get("business_tag"));
        Assert.assertTrue(
                ((List<?>) annotated.get("edges"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(
                                        item ->
                                                ((Number) item.get("business_match_count"))
                                                                .intValue()
                                                        > 0));

        Map<String, Object> diagnostics = business.diagnostics("table:BANK.T", 0, 20);
        Assert.assertTrue(((Number) diagnostics.get("total")).intValue() >= 4);
        Assert.assertTrue(((Map<?, ?>) diagnostics.get("status_counts")).containsKey("candidate"));
        Assert.assertFalse(((List<?>) business.diagnostics(target, 1, 1).get("items")).isEmpty());
    }

    @Test
    public void testRestrictsOnlyBusinessEntryEdgesAndKeepsLineageContext() {
        LineageGraph graph = graph();
        BusinessIndex business = graph.business();
        String root = "column:BANK.T::X";

        Map<String, Object> upstream = business.fieldUpstream(root, "票据垫款", 3, 20, false, 20);
        Assert.assertEquals("upstream", upstream.get("direction"));
        Assert.assertEquals("resolved", upstream.get("business_certainty"));
        Assert.assertTrue(
                ((List<?>) upstream.get("edges"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .allMatch(
                                        item ->
                                                ((Number) item.get("business_match_count"))
                                                                .intValue()
                                                        > 0));

        Map<String, Object> both = business.fieldLineage(root, "票据垫款", "both", 3, 20, false, 20);
        Assert.assertTrue(
                ((List<?>) both.get("nodes"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(item -> "column:BANK.U::X".equals(item.get("id"))));
        Map<String, Object> upstreamCycle = business.fieldUpstream(root, "票据垫款", 10, 20, false, 20);
        Assert.assertFalse(
                ((List<?>) upstreamCycle.get("nodes"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(item -> "column:BANK.U::X".equals(item.get("id"))));
        Map<String, Object> downstreamCycle =
                business.fieldLineage(root, "票据垫款", "downstream", 3, 20, false, 20);
        Assert.assertTrue(
                ((List<?>) downstreamCycle.get("edges"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(
                                        item ->
                                                "column:BANK.U::X".equals(item.get("source"))
                                                        && root.equals(item.get("target"))));
        Assert.assertTrue(
                ((List<?>) downstreamCycle.get("edges"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .allMatch(
                                        item ->
                                                ((Number) item.get("business_match_count"))
                                                                .intValue()
                                                        == 0));
        Map<String, Object> candidate =
                business.fieldLineage("column:BANK.T::Z", "保函", "upstream", 3, 20, false, 20);
        Assert.assertEquals(true, candidate.get("candidate_business"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> business.fieldLineage("table:BANK.T", "票据垫款", "upstream", 2, 10, false, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        business.fieldLineage(
                                "column:BANK.T::X", "missing", "upstream", 2, 10, false, 10));
    }

    @Test
    public void testNormalizesBusinessNamesByLine() {
        Assert.assertEquals("单位贷款", BusinessIndex.businessName("'单位贷款' AS YWGSBM", "std"));
        Assert.assertEquals("原始表达式", BusinessIndex.businessName("原始表达式", "east"));
        Assert.assertEquals("", BusinessIndex.businessName("T.YWGSBM", "east"));
        Assert.assertEquals("", BusinessIndex.businessName("CASE WHEN X=1 THEN '贷款' END", "std"));
        Assert.assertEquals("", BusinessIndex.businessName("CONST: NULL", "east"));
        Assert.assertEquals("", BusinessIndex.businessName(1, "east"));
    }

    @Test
    public void testInheritsGroupedBusinessOnlyFromUniqueMatchingValueInputs() {
        java.util.LinkedHashMap<String, Map<String, Object>> paths =
                new java.util.LinkedHashMap<>();
        paths.put("p-1", Map.of("YWGSBM", "贷款", "expression", "COALESCE(A.X,B.X)"));
        paths.put("p-2", Map.of("source", "S.A"));
        paths.put("p-3", Map.of("source", "S.B"));
        paths.put("p-4", Map.of("source", "S.UNRELATED"));
        paths.put("p-5", Map.of("source", "S.A"));
        ValueLineageDecider sql =
                new ValueLineageDecider() {
                    public boolean suppliesTargetValue(Map<String, Object> relation) {
                        return true;
                    }

                    public Map<String, Object> businessValuePlan(
                            Map<String, Object> logic,
                            String expression,
                            List<LineageSource> sources) {
                        return Map.of("op", "unknown", "group_inputs", List.of("S.A::X", "S.B::X"));
                    }
                };
        List<LineageSource> sources =
                List.of(
                        LineageSource.column("S.RAW_A::X", "p-2"),
                        LineageSource.column("S.RAW_B::X", "p-3"),
                        LineageSource.column("S.RAW_C::X", "p-4"));
        BusinessIndex business = grouped(paths, sources, sql);
        Assert.assertEquals(
                Set.of("p-1", "p-2", "p-3", "p-5"),
                business.records("贷款", "column:S.OUT::X").stream()
                        .map(row -> String.valueOf(row.get("path")))
                        .collect(java.util.stream.Collectors.toSet()));
        Assert.assertEquals(2, business.relationIndexes("贷款", "column:S.OUT::X").size());
        Assert.assertTrue(
                business.diagnostics("column:S.OUT::X", 0, 100).toString().contains("sources 未登记"));
        Assert.assertTrue(
                business.diagnostics("column:S.OUT::X", 0, 100)
                        .toString()
                        .contains("branch_group"));
        paths.put("p-3", Map.of("YWGSBM", "其他业务", "source", "S.B"));
        Assert.assertEquals(
                1, grouped(paths, sources, sql).records("贷款", "column:S.OUT::X").size());
        paths.put("p-3", Map.of("source", "S.B"));
        paths.put("p-2", Map.of("YWGSBM", "T.TECH_LABEL", "source", "S.A"));
        Assert.assertEquals(
                "unresolved",
                ((Map<?, ?>)
                                ((List<?>)
                                                grouped(paths, sources, sql)
                                                        .diagnostics("column:S.OUT::X", 0, 100)
                                                        .get("items"))
                                        .get(1))
                        .get("status"));
    }

    private BusinessIndex grouped(
            Map<String, Map<String, Object>> paths,
            List<LineageSource> sources,
            ValueLineageDecider sql) {
        return new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1.0",
                                        "grouped",
                                        "grouped.sql",
                                        List.of(
                                                new Derivation(
                                                        "S.OUT::X", sources, paths, Map.of())),
                                        Map.of("business_line", "east"))),
                        List.of(),
                        sql)
                .business();
    }

    private LineageGraph graph() {
        Derivation labelled =
                new Derivation(
                        "BANK.T::X",
                        List.of(
                                LineageSource.column("BANK.A::X", "path-1"),
                                LineageSource.column("BANK.A::X", "path-1-1"),
                                LineageSource.column("BANK.U::X", "cycle")),
                        Map.of(
                                "path-1", Map.of("YWGSBM", "'票据垫款' AS YWGSBM", "expression", "A.X"),
                                "path-1-1", Map.of("expression", "A.X")),
                        Map.of());
        Derivation candidate =
                new Derivation(
                        "BANK.T::Z",
                        List.of(LineageSource.column("BANK.A::Z", "case")),
                        Map.of(
                                "case",
                                Map.of(
                                        "YWGSBM",
                                        "CASE WHEN A.Z='1' THEN '保函' ELSE '贷款' END",
                                        "expression",
                                        "A.Z")),
                        Map.of());
        Derivation technical =
                new Derivation(
                        "BANK.T::TECH",
                        List.of(LineageSource.column("BANK.A::TECH", "technical")),
                        Map.of(
                                "technical",
                                Map.of("BIZ_LABEL", "STD_ROUTE", "expression", "A.TECH")),
                        Map.of());
        Derivation unknown =
                new Derivation(
                        "BANK.T::UNKNOWN",
                        List.of(LineageSource.column("BANK.A::UNKNOWN", "unknown")),
                        Map.of("unknown", Map.of("YWGSBM", 1, "expression", "A.UNKNOWN")),
                        Map.of());
        Derivation downstream =
                new Derivation(
                        "BANK.U::X",
                        List.of(LineageSource.column("BANK.T::X", "select")),
                        Map.of("select", Map.of("expression", "T.X")),
                        Map.of());
        LineageDocumentDO document =
                new LineageDocumentDO(
                        "1.0",
                        "business",
                        "business.sql",
                        List.of(labelled, candidate, technical, unknown, downstream),
                        Map.of("business_line", "east"));
        ValueLineageDecider sql =
                new ValueLineageDecider() {
                    public boolean suppliesTargetValue(Map<String, Object> relation) {
                        return true;
                    }

                    public Map<String, Object> businessValuePlan(
                            Map<String, Object> logic,
                            String expression,
                            List<LineageSource> sources) {
                        if (expression.startsWith("CASE")) {
                            return Map.of(
                                    "op",
                                    "case",
                                    "branches",
                                    List.of(
                                            Map.of(
                                                    "condition",
                                                    "(A.Z = '1') IS TRUE",
                                                    "value",
                                                    Map.of("op", "literal", "value", "保函")),
                                            Map.of(
                                                    "condition",
                                                    "(A.Z = '1') IS NOT TRUE",
                                                    "value",
                                                    Map.of("op", "literal", "value", "贷款"))));
                        }
                        return ValueLineageDecider.super.businessValuePlan(
                                logic, expression, sources);
                    }
                };
        return new LineageGraph(List.of(document), List.of(), sql);
    }
}
