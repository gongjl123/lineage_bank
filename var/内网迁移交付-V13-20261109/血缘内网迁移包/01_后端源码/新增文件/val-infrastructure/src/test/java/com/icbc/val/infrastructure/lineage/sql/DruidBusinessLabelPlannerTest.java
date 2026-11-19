package com.icbc.val.infrastructure.lineage.sql;

import com.icbc.val.domain.model.lineage.LineageSource;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class DruidBusinessLabelPlannerTest {
    private final DruidBusinessLabelPlanner planner = new DruidBusinessLabelPlanner();

    @Test
    public void testPlanLiteralsPreserveOutputsAndIgnoreFilterLiterals() {
        assertEquals(Map.of("op", "literal", "value", "保函"), plan("CONST: '保函'"));
        assertEquals(Map.of("op", "literal", "value", "12"), plan("12"));
        assertEquals(Map.of("op", "literal", "value", ""), plan("NULL"));
        var result = plan("SELECT '保函' FROM S.T WHERE FLAG = '技术路由'");
        assertEquals("保函", result.get("value"));
        assertEquals("S.T", result.get("driver_table"));
        assertTrue(result.get("filter_condition").toString().contains("技术路由"));
    }

    @Test
    public void testPlanResolvesPhysicalAliasesAndUniqueSourceFallback() {
        var result =
                planner.plan(
                        Map.of("sql_fragment", "SELECT t.LABEL FROM S.T t"), "t.LABEL", List.of());
        assertEquals("ref", result.get("op"));
        assertEquals("S.T::LABEL", result.get("ref"));
        assertEquals("S.T::LABEL", plan("S.T.LABEL").get("ref"));
        assertEquals(
                "S.T::LABEL",
                planner.plan(Map.of(), "LABEL", List.of(LineageSource.column("s.t::label", "p")))
                        .get("ref"));
        assertEquals(
                "unknown",
                planner.plan(
                                Map.of(),
                                "LABEL",
                                List.of(
                                        LineageSource.column("S.A::LABEL", "p"),
                                        LineageSource.column("S.B::LABEL", "p")))
                        .get("op"));
        assertEquals("unknown", plan("SELECT LABEL FROM S.A a JOIN S.B b ON a.ID=b.ID").get("op"));
        assertEquals(
                "unknown",
                planner.plan(
                                Map.of(),
                                "missing.LABEL",
                                List.of(LineageSource.column("S.T::LABEL", "p")))
                        .get("op"));
    }

    @Test
    public void testPlanCaseOutputsKeepOrderedPositiveAndNegativeChecks() {
        var result = plan("SELECT CASE WHEN t.CODE='01' THEN '保函' ELSE '其他' END FROM S.T t");
        var branches = branches(result);
        assertEquals(2, branches.size());
        assertEquals(Map.of("op", "literal", "value", "保函"), branches.get(0).get("value"));
        assertEquals(Map.of("op", "literal", "value", "其他"), branches.get(1).get("value"));
        assertEquals(
                List.of(Map.of("ref", "S.T::CODE", "value", "01", "expected", true)),
                branches.get(0).get("checks"));
        assertEquals(
                List.of(Map.of("ref", "S.T::CODE", "value", "01", "expected", false)),
                branches.get(1).get("checks"));
        assertTrue(branches.get(1).get("condition").toString().contains("IS NOT TRUE"));
        assertEquals(
                branches,
                branches(plan("SELECT CASE t.CODE WHEN '01' THEN '保函' ELSE '其他' END FROM S.T t")));
        assertEquals(
                branches.get(0).get("checks"),
                branches(plan("SELECT CASE WHEN '01'=t.CODE THEN '保函' END FROM S.T t"))
                        .get(0)
                        .get("checks"));
    }

    @Test
    public void testPlanCoalesceGroupsReferencesAndStopsAtLiteralDefault() {
        var result = plan("SELECT COALESCE(t.B, t.A, t.B) FROM S.T t");
        assertEquals(List.of("S.T::A", "S.T::B"), result.get("group_inputs"));
        assertEquals(3, branches(result).size());
        var defaults = plan("SELECT COALESCE(NULL, t.A, '其他', t.B) FROM S.T t");
        assertFalse(defaults.containsKey("group_inputs"));
        assertEquals(2, branches(defaults).size());
        assertEquals(
                Map.of("op", "literal", "value", "其他"), branches(defaults).get(1).get("value"));
        assertTrue(branches(defaults).get(1).get("condition").toString().contains("IS NULL"));
        assertEquals(2, branches(plan("SELECT NVL(t.A, '其他') FROM S.T t")).size());
    }

    @Test
    public void testPlanSubqueryRetainsFilterAndRejectsAmbiguousProjection() {
        var result = plan("SELECT q.LABEL FROM (SELECT '保函' AS LABEL FROM S.T WHERE CODE='01') q");
        var branch = branches(result).get(0);
        assertEquals(Map.of("op", "literal", "value", "保函"), branch.get("value"));
        assertTrue(branch.get("condition").toString().contains("01"));
        assertEquals(
                "unknown",
                plan("SELECT q.LABEL FROM (SELECT '保函' AS LABEL, '其他' AS LABEL FROM S.T) q")
                        .get("op"));
    }

    @Test
    public void testPlanMissingInvalidAndUnsupportedExpressionsRemainUnknown() {
        for (String expression :
                new String[] {null, "", " ", "CASE WHEN", "SELECT A,B FROM S.T", "UPPER('a')"}) {
            var result = plan(expression);
            assertEquals("expression: " + expression, "unknown", result.get("op"));
            assertFalse(result.get("reason").toString().isBlank());
        }
    }

    @Test
    public void testPlanCaseBranchLimitKeepsUnexpandedRemainderUnknown() {
        var sql = new StringBuilder("CASE");
        for (int index = 0; index < 65; index++) {
            sql.append(" WHEN CODE='").append(index).append("' THEN '标签'");
        }
        var branches = branches(plan(sql.append(" ELSE '其他' END").toString()));
        assertEquals(65, branches.size());
        assertEquals("unknown", ((Map<?, ?>) branches.get(64).get("value")).get("op"));
    }

    private Map<String, Object> plan(String expression) {
        return planner.plan(Map.of(), expression, List.of());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> branches(Map<String, Object> plan) {
        assertEquals("case", plan.get("op"));
        return (List<Map<String, Object>>) plan.get("branches");
    }
}
