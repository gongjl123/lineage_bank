package com.icbc.val.domain.model.lineage.graph;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.LineageSource;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class BusinessLabelResolverTest {
    private final ValueLineageDecider sql =
            new ValueLineageDecider() {
                public boolean suppliesTargetValue(Map<String, Object> value) {
                    return true;
                }

                public Map<String, Object> businessValuePlan(
                        Map<String, Object> logic, String expression, List<LineageSource> sources) {
                    if (expression.startsWith("'")) {
                        return Map.of(
                                "op",
                                "literal",
                                "value",
                                expression.substring(1, expression.length() - 1));
                    }
                    if (expression.contains("::")) {
                        return Map.of(
                                "op", "ref", "ref", expression, "filter_condition", "DT = 'batch'");
                    }
                    return Map.of("op", "unknown", "reason", "Unsupported test expression");
                }
            };

    @Test
    public void testReadsOnlyOutputValuesKeepsEvidenceAndReportsUncertainty() {
        List<Map<String, Object>> records =
                new ArrayList<>(
                        List.of(
                                record("S.A::TECH_LABEL", "p", "S.B::TECH_LABEL"),
                                record("S.B::TECH_LABEL", "p", "'保函'")));
        BusinessLabelResolver resolver = new BusinessLabelResolver(records, sql);
        Map<String, Object> result = resolver.resolve(Map.of(), "S.A::TECH_LABEL", List.of());
        Map<?, ?> label = (Map<?, ?>) ((List<?>) result.get("labels")).get(0);
        Assert.assertEquals("保函", label.get("name"));
        Assert.assertEquals(2, ((List<?>) label.get("evidence")).size());
        Assert.assertFalse(((List<?>) label.get("conditions")).isEmpty());
        Assert.assertTrue(((List<?>) result.get("issues")).isEmpty());
        Assert.assertEquals(result, resolver.resolve(Map.of(), "S.A::TECH_LABEL", List.of()));
        Assert.assertFalse(label.containsKey("_bindings"));
        Assert.assertTrue(
                ((List<?>)
                                resolver.resolve(Map.of(), "S.MISSING::TECH_LABEL", List.of())
                                        .get("issues"))
                        .toString()
                        .contains("未采集"));
        records.add(record("S.B::TECH_LABEL", "q", "'信用证'"));
        result =
                new BusinessLabelResolver(records, sql)
                        .resolve(Map.of(), "S.A::TECH_LABEL", List.of());
        Assert.assertEquals(2, ((List<?>) result.get("labels")).size());
        Assert.assertTrue(result.get("issues").toString().contains("多份定义"));
        BusinessLabelResolver cycle =
                new BusinessLabelResolver(
                        List.of(
                                record("S.A::TECH_LABEL", "p", "S.B::TECH_LABEL"),
                                record("S.B::TECH_LABEL", "p", "S.A::TECH_LABEL")),
                        sql);
        Assert.assertTrue(
                cycle.resolve(Map.of(), "S.A::TECH_LABEL", List.of())
                        .get("issues")
                        .toString()
                        .contains("循环"));
        Assert.assertTrue(
                cycle.resolve(Map.of(), "S.B::TECH_LABEL", List.of())
                        .get("issues")
                        .toString()
                        .contains("循环"));
        Assert.assertTrue(
                ((List<?>) resolver.resolve(Map.of(), "''", List.of()).get("labels")).isEmpty());
        Assert.assertTrue(
                new BusinessLabelResolver(
                                List.of(
                                        Map.of(
                                                "target",
                                                "column:S.EMPTY::TECH_LABEL",
                                                "document",
                                                "test",
                                                "sources",
                                                List.of(),
                                                "transform_logic",
                                                Map.of())),
                                sql)
                        .resolve(Map.of(), "S.EMPTY::TECH_LABEL", List.of())
                        .get("issues")
                        .toString()
                        .contains("缺少"));
    }

    @Test
    public void testBoundsDeepAndWideLabelDefinitions() {
        List<Map<String, Object>> chain = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            chain.add(record("S.T" + i + "::TECH_LABEL", "p", "S.T" + (i + 1) + "::TECH_LABEL"));
        }
        chain.add(record("S.T25::TECH_LABEL", "p", "'END'"));
        Assert.assertTrue(
                new BusinessLabelResolver(chain, sql)
                        .resolve(Map.of(), "S.T0::TECH_LABEL", List.of())
                        .get("issues")
                        .toString()
                        .contains("20层"));
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            many.add(record("S.A::TECH_LABEL", "p" + i, "'" + i + "'"));
        }
        Map<String, Object> result =
                new BusinessLabelResolver(many, sql)
                        .resolve(Map.of(), "S.A::TECH_LABEL", List.of());
        Assert.assertEquals(64, ((List<?>) result.get("labels")).size());
        Assert.assertTrue(result.get("issues").toString().contains("64项"));
    }

    private Map<String, Object> record(String target, String path, String expression) {
        return Map.of(
                "target",
                "column:" + target,
                "document",
                "test",
                "sources",
                List.of(
                        expression.contains("::")
                                ? LineageSource.column(expression, path)
                                : LineageSource.constant(expression, path)),
                "transform_logic",
                Map.of(path, Map.of("BIZ_LABEL", "STD_ROUTE", "expression", expression)));
    }
}
