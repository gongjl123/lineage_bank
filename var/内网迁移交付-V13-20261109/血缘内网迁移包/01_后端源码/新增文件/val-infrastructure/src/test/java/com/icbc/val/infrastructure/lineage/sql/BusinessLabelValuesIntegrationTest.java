package com.icbc.val.infrastructure.lineage.sql;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@org.junit.runner.RunWith(org.mockito.junit.MockitoJUnitRunner.class)
public class BusinessLabelValuesIntegrationTest {
    private final DruidValueLineageDecider sql = new DruidValueLineageDecider();

    @Test
    public void testResolvesFiveBusinessesInsteadOfThreeTechnicalRoutes() {
        String root = "column:S.EAST::HTBH";
        Derivation entry =
                new Derivation(
                        "S.EAST::HTBH",
                        List.of(
                                LineageSource.column("S.Y12::ID", "p1"),
                                LineageSource.column("S.Y11::ID", "p2"),
                                LineageSource.column("S.Y12::ID", "p3"),
                                LineageSource.column("S.Y24::ID", "p4")),
                        Map.of(
                                "p1",
                                entry("S.Y12"),
                                "p2",
                                entry("S.Y11"),
                                "p3",
                                entry("S.Y12"),
                                "p4",
                                entry("S.Y24")),
                        Map.of());
        List<Derivation> rows =
                new ArrayList<>(
                        List.of(
                                entry,
                                definition(
                                        "S.Y12::TECH_LABLE",
                                        "STD_BH",
                                        "CASE WHEN T.TECH_LABEL_DESC='02：国际/国内保函' THEN '国际/国内保函' "
                                                + "WHEN T.TECH_LABEL_DESC='03：国际贸易项下融资性风险参贷' THEN '国际贸易项下融资性风险参贷' "
                                                + "WHEN T.TECH_LABEL_DESC='06：其他担保类业务（提货担保+提单背书）' THEN '其他担保类业务（提货担保+提单背书）' "
                                                + "ELSE T.TECH_LABEL_DESC END",
                                        "S.STD_BH T"),
                                definition(
                                        "S.Y11::TECH_LABLE",
                                        "STD_LC",
                                        "T.TECH_LABEL_DESC",
                                        "S.STD_LC T"),
                                definition(
                                        "S.Y24::TECH_LABLE",
                                        "STD_LOAN",
                                        "T.TECH_LABEL",
                                        "S.STD_LOAN T"),
                                definition("S.STD_LC::TECH_LABEL_DESC", "", "JSBQ", "S.V_LC"),
                                definition("S.STD_LOAN::TECH_LABEL", "", "JSBQ", "S.V_LOAN"),
                                definition("S.V_LC::JSBQ", "", "T.TECH_LABEL_DESC", "S.DATA_LC T"),
                                definition(
                                        "S.V_LOAN::JSBQ", "", "T.TECH_LABEL_DESC", "S.DATA_LOAN T"),
                                definition(
                                        "S.DATA_LC::TECH_LABEL_DESC", "", "CONST:'国际/国内信用证'", ""),
                                definition(
                                        "S.DATA_LOAN::TECH_LABEL_DESC", "", "CONST:'贷款承诺信息'", "")));
        rows.add(
                rows.get(
                        8)); // Same output in multiple definitions must still carry an uncertainty
                             // warning.
        LineageGraph raw = graph(rows);
        MappedLineageGraph mapped =
                new MappedLineageGraph(
                        raw,
                        new TableNameMapper(
                                Map.of("S.Y12", "BUS.GUARANTEE"), Map.of(), "", "", "memory", null),
                        NameDictionary.empty());
        Set<String> expected =
                Set.of("国际/国内保函", "国际贸易项下融资性风险参贷", "其他担保类业务（提货担保+提单背书）", "国际/国内信用证", "贷款承诺信息");
        for (LineageGraph graph : List.of(raw, mapped.projectedGraph())) {
            Assert.assertEquals(expected, names(graph, root));
            Map<String, Object> diagnostics = graph.business().diagnostics(root, 0, 100);
            Assert.assertEquals(4, diagnostics.get("total"));
            List<?> details = (List<?>) diagnostics.get("items");
            Assert.assertTrue(details.toString().contains("未采集标签字段定义"));
            Assert.assertTrue(details.toString().contains("多份定义"));
            for (Object detail : details) {
                List<?> labels = (List<?>) ((Map<?, ?>) detail).get("labels");
                for (Object item : labels) {
                    Map<?, ?> label = (Map<?, ?>) item;
                    Assert.assertFalse(((List<?>) label.get("evidence")).isEmpty());
                    Assert.assertFalse(((List<?>) label.get("conditions")).isEmpty());
                }
            }
            Assert.assertEquals("partial", ((Map<?, ?>) details.get(0)).get("status"));
            Assert.assertEquals(2, graph.business().relationIndexes("国际/国内保函", root).size());
            Assert.assertEquals(
                    true,
                    graph.business()
                            .fieldUpstream(root, "国际/国内保函", 2, 40, false, 100)
                            .get("candidate_business"));
            Assert.assertEquals(
                    false,
                    graph.business()
                            .fieldUpstream(root, "国际/国内保函", 2, 40, false, 100)
                            .get("business_propagated"));
        }
        Assert.assertTrue(
                raw.business()
                        .diagnostics("column:S.Y12::TECH_LABLE", 0, 10)
                        .toString()
                        .contains("technical"));
        Assert.assertEquals(
                raw.business().diagnostics(root, 0, 100),
                mapped.business().diagnostics(root, 0, 100));
    }

    @Test
    public void testKeepsOnlyCaseOutputsAndExcludesKnownImpossibleElseValues() {
        Derivation root =
                new Derivation(
                        "S.OUT::X",
                        List.of(LineageSource.column("S.SOURCE::ID", "p")),
                        Map.of(
                                "p",
                                Map.of(
                                        "YWGSBM",
                                        "CASE WHEN T.TECH_LABEL_DESC='02：保函' THEN '保函' ELSE T.TECH_LABEL_DESC END",
                                        "expression",
                                        "T.ID",
                                        "sql_fragment",
                                        "SELECT T.ID FROM S.SOURCE T WHERE T.DT='batch'")),
                        Map.of());
        Assert.assertEquals(
                Set.of("保函"),
                names(
                        graph(
                                List.of(
                                        root,
                                        definition(
                                                "S.SOURCE::TECH_LABEL_DESC",
                                                "STD_ROUTE",
                                                "'02：保函'",
                                                ""))),
                        "column:S.OUT::X"));
        root =
                new Derivation(
                        "S.OUT::X",
                        List.of(LineageSource.column("S.SOURCE::ID", "p")),
                        Map.of(
                                "p",
                                Map.of(
                                        "YWGSBM",
                                        "CASE WHEN T.FLAG='do-not-use-as-label' THEN '001' ELSE '贷款' END",
                                        "expression",
                                        "T.ID",
                                        "sql_fragment",
                                        "SELECT T.ID FROM S.SOURCE T")),
                        Map.of());
        Assert.assertEquals(Set.of("001", "贷款"), names(graph(List.of(root)), "column:S.OUT::X"));
        root =
                new Derivation(
                        "S.OUT::X",
                        List.of(LineageSource.column("S.SOURCE::ID", "p")),
                        Map.of(
                                "p",
                                Map.of(
                                        "YWGSBM",
                                        "CONCAT('保函','贷款')",
                                        "expression",
                                        "T.ID",
                                        "sql_fragment",
                                        "SELECT T.ID FROM S.SOURCE T")),
                        Map.of());
        LineageGraph unsupported = graph(List.of(root));
        Assert.assertTrue(names(unsupported, "column:S.OUT::X").isEmpty());
        Assert.assertTrue(
                unsupported
                        .business()
                        .diagnostics("column:S.OUT::X", 0, 10)
                        .toString()
                        .contains("暂不支持"));
    }

    @Test
    public void testLabelAssignmentsDoNotInventBusinessAnnotationsAndFallbackStaysWithinEachPath() {
        Derivation code = definition("S.CODE::TECH_LABEL", "", "'001'", "");
        Derivation route = definition("S.ROUTE::TECH_LABEL", "", "'STD_ROUTE'", "");
        Assert.assertTrue(names(graph(List.of(code, route)), "").isEmpty());
        Derivation root =
                new Derivation(
                        "S.OUT::X",
                        List.of(
                                LineageSource.column("S.A::TECH_LABEL", "a"),
                                LineageSource.column("S.B::TECH_LABEL", "b")),
                        Map.of(
                                "a",
                                Map.of("YWGSBM", "TECH_LABEL"),
                                "b",
                                Map.of("YWGSBM", "TECH_LABEL")),
                        Map.of());
        LineageGraph graph =
                graph(
                        List.of(
                                root,
                                definition("S.A::TECH_LABEL", "STD_ROUTE", "'保函'", ""),
                                definition("S.B::TECH_LABEL", "STD_ROUTE", "'贷款'", ""),
                                code,
                                route));
        Assert.assertEquals(Set.of("保函", "贷款"), names(graph, ""));
        Assert.assertEquals(
                "a", graph.business().records("保函", "column:S.OUT::X").get(0).get("path"));
        Assert.assertEquals(
                "b", graph.business().records("贷款", "column:S.OUT::X").get(0).get("path"));
    }

    @Test
    public void testBindsAliasesAndSubqueryProjectionsConservatively() {
        Map<String, Object> query =
                Map.of("sql_fragment", "SELECT T.ID FROM S.A T JOIN S.B U ON T.ID=U.ID");
        Assert.assertEquals(
                "S.A::TECH_LABEL",
                sql.businessValuePlan(query, "T.TECH_LABEL", List.of()).get("ref"));
        Assert.assertEquals(
                "S.B::TECH_LABEL",
                sql.businessValuePlan(query, "U.TECH_LABEL", List.of()).get("ref"));
        List<LineageSource> fallback = List.of(LineageSource.column("S.OTHER::TECH_LABEL", "p"));
        Assert.assertEquals(
                "unknown", sql.businessValuePlan(query, "Z.TECH_LABEL", fallback).get("op"));
        Assert.assertEquals(
                "unknown", sql.businessValuePlan(query, "TECH_LABEL", fallback).get("op"));
        Assert.assertEquals(
                "S.OTHER::TECH_LABEL",
                sql.businessValuePlan(Map.of(), "TECH_LABEL", fallback).get("ref"));
        Assert.assertEquals(
                "S.A::TECH_LABEL",
                sql.businessValuePlan(Map.of(), "S.A.TECH_LABEL", List.of()).get("ref"));
        Assert.assertEquals(
                "unknown",
                sql.businessValuePlan(
                                Map.of(),
                                "TECH_LABEL",
                                List.of(
                                        fallback.get(0),
                                        LineageSource.column("S.SECOND::TECH_LABEL", "p")))
                        .get("op"));
        Assert.assertEquals(
                "unknown",
                sql.businessValuePlan(
                                Map.of("sql_fragment", "SELECT T.X FROM S.A T JOIN S.B T ON 1=1"),
                                "T.TECH_LABEL",
                                fallback)
                        .get("op"));
        Assert.assertEquals(
                "case",
                sql.businessValuePlan(
                                Map.of(
                                        "sql_fragment",
                                        "SELECT Q.X FROM (SELECT T.TECH_LABEL AS X FROM S.A T WHERE T.DT='batch') Q"),
                                "Q.X",
                                List.of())
                        .get("op"));
        Assert.assertEquals(
                "S.A::TECH_LABEL",
                sql.businessValuePlan(
                                Map.of(
                                        "sql_fragment",
                                        "SELECT Q.X FROM (SELECT T.TECH_LABEL AS X FROM S.A T) Q"),
                                "Q.X",
                                List.of())
                        .get("ref"));
        Assert.assertEquals(
                "S.A::TECH_LABEL",
                sql.businessValuePlan(
                                Map.of("sql_fragment", "SELECT TECH_LABEL FROM S.A"),
                                "TECH_LABEL",
                                List.of())
                        .get("ref"));
        Assert.assertEquals(
                "保函",
                sql.businessValuePlan(Map.of(), "CONST:'保函' AS TECH_LABEL /*comment*/", List.of())
                        .get("value"));
        Assert.assertEquals("42", sql.businessValuePlan(Map.of(), "42", List.of()).get("value"));
        Assert.assertEquals("", sql.businessValuePlan(Map.of(), "NULL", List.of()).get("value"));
        Assert.assertEquals("unknown", sql.businessValuePlan(Map.of(), "", List.of()).get("op"));
        Assert.assertEquals(
                "unknown", sql.businessValuePlan(Map.of(), "CASE WHEN (", List.of()).get("op"));
        Assert.assertEquals(
                "case",
                sql.businessValuePlan(
                                query, "CASE T.FLAG WHEN 'A' THEN '甲' ELSE '乙' END", List.of())
                        .get("op"));
        Assert.assertEquals(
                "case",
                sql.businessValuePlan(query, "CASE WHEN 'A'=T.FLAG THEN '甲' END", List.of())
                        .get("op"));
        Map<String, Object> coalesce =
                sql.businessValuePlan(
                        query, "COALESCE(NULL,T.TECH_LABEL,'其他','unreachable')", List.of());
        Assert.assertEquals(2, ((List<?>) coalesce.get("branches")).size());
        Assert.assertFalse(coalesce.toString().contains("unreachable"));
        StringBuilder wide = new StringBuilder("CASE ");
        for (int i = 0; i < 70; i++) {
            wide.append("WHEN T.FLAG='").append(i).append("' THEN '").append(i).append("' ");
        }
        Map<String, Object> bounded =
                sql.businessValuePlan(query, wide.append("END").toString(), List.of());
        Assert.assertEquals(65, ((List<?>) bounded.get("branches")).size());
        Assert.assertTrue(bounded.toString().contains("超过64个分支"));
    }

    @Test
    public void testResolvesNvlDefaultsAndDoesNotPromoteUndeclaredCodeFields() {
        Derivation root =
                new Derivation(
                        "S.OUT::X",
                        List.of(LineageSource.column("S.BASE::ID", "p")),
                        Map.of(
                                "p",
                                Map.of(
                                        "YWGSBM",
                                        "NVL(T.TECH_LABEL_DESC,'个人客户')",
                                        "expression",
                                        "T.ID",
                                        "sql_fragment",
                                        "SELECT T.ID FROM S.BASE T")),
                        Map.of());
        LineageGraph graph = graph(List.of(root));
        Assert.assertEquals(Set.of("个人客户"), names(graph, "column:S.OUT::X"));
        Assert.assertTrue(
                graph.business().diagnostics("column:S.OUT::X", 0, 100).toString().contains("未采集"));
        Derivation codeRoot =
                new Derivation(
                        "S.CODES::X",
                        List.of(LineageSource.column("S.BASE::ID", "p")),
                        Map.of(
                                "p",
                                Map.of(
                                        "YWGSBM",
                                        "T.TECH_LABEL_CD",
                                        "expression",
                                        "T.ID",
                                        "sql_fragment",
                                        "SELECT T.ID FROM S.BASE T")),
                        Map.of());
        graph = graph(List.of(codeRoot, definition("S.BASE::TECH_LABEL_CD", "", "'02'", "")));
        Assert.assertTrue(names(graph, "column:S.CODES::X").isEmpty());
        Assert.assertTrue(
                graph.business()
                        .diagnostics("column:S.CODES::X", 0, 100)
                        .toString()
                        .contains("缺少标签字段加工表达式"));
        Assert.assertEquals(
                "case", sql.businessValuePlan(Map.of(), "NVL(NULL,'默认')", List.of()).get("op"));
        Assert.assertEquals(
                "unknown",
                sql.businessValuePlan(Map.of(), "NVL('甲','乙','丙')", List.of()).get("op"));
    }

    @Test
    public void testMatches6GroupedInputsAndNormalizesLiteralAnnotations() {
        String query =
                "SELECT COALESCE(A.X,B.X) AS X FROM S.DRIVER T LEFT JOIN S.A A ON T.ID=A.ID LEFT JOIN S.B B ON T.ID=B.ID LEFT JOIN S.C C ON T.ID=C.ID";
        Map<String, Map<String, Object>> paths = new java.util.LinkedHashMap<>();
        paths.put(
                "p-1",
                Map.of(
                        "YWGSBM",
                        "信用卡专项分期",
                        "expression",
                        "COALESCE(A.X,B.X)",
                        "sql_fragment",
                        query));
        paths.put("p-2", Map.of("source", "S.A", "expression", "'表内信贷'"));
        paths.put("p-3", Map.of("source", "S.B", "expression", "'表内信贷'"));
        paths.put("p-4", Map.of("source", "S.C", "expression", "'表内信贷'"));
        List<LineageSource> sources =
                List.of(
                        LineageSource.column("S.RAW_A::X", "p-2"),
                        LineageSource.column("S.RAW_B::X", "p-3"),
                        LineageSource.column("S.RAW_C::X", "p-4"));
        LineageGraph grouped = graph(List.of(new Derivation("S.OUT::X", sources, paths, Map.of())));
        Assert.assertEquals(
                Set.of("p-1", "p-2", "p-3"),
                grouped.business().records("信用卡专项分期", "column:S.OUT::X").stream()
                        .map(row -> String.valueOf(row.get("path")))
                        .collect(Collectors.toSet()));
        Assert.assertEquals(
                2, grouped.business().relationIndexes("信用卡专项分期", "column:S.OUT::X").size());
        Assert.assertEquals(3, grouped.stats().get("relations"));
        Assert.assertFalse(
                sql.businessValuePlan(Map.of("sql_fragment", query), "COALESCE(A.X,Z.X)", List.of())
                        .containsKey("group_inputs"));
        Assert.assertFalse(
                sql.businessValuePlan(
                                Map.of("sql_fragment", query), "COALESCE(A.X,'其他')", List.of())
                        .containsKey("group_inputs"));
        paths.put(
                "p-1",
                Map.of(
                        "YWGSBM",
                        "信用卡专项分期",
                        "expression",
                        "COALESCE(A.OTHER,B.OTHER)",
                        "sql_fragment",
                        query));
        Assert.assertEquals(
                1,
                graph(List.of(new Derivation("S.OUT::X", sources, paths, Map.of())))
                        .business()
                        .records("信用卡专项分期", "column:S.OUT::X")
                        .size());

        Derivation literals =
                new Derivation(
                        "S.LITERALS::X",
                        List.of(),
                        Map.of(
                                "constant", Map.of("YWGSBM", "CONST:代理同业付款"),
                                "empty", Map.of("YWGSBM", "'' AS Biz_Label /*业务标签*/"),
                                "quoted", Map.of("YWGSBM", "'业务''名称' AS YWGSBM /*业务标签*/"),
                                "function", Map.of("YWGSBM", "SUBSTR(YWBQ,1,200)")),
                        Map.of());
        LineageGraph literalGraph = graph(List.of(literals));
        Assert.assertEquals(Set.of("代理同业付款", "业务'名称"), names(literalGraph, "column:S.LITERALS::X"));
        List<?> diagnostics =
                (List<?>)
                        literalGraph
                                .business()
                                .diagnostics("column:S.LITERALS::X", 0, 100)
                                .get("items");
        Assert.assertEquals("empty", ((Map<?, ?>) diagnostics.get(1)).get("status"));
        Assert.assertEquals("rule", ((Map<?, ?>) diagnostics.get(2)).get("method"));
    }

    private Map<String, Object> entry(String table) {
        return Map.of(
                "YWGSBM",
                "T.TECH_LABLE",
                "expression",
                "T.ID",
                "sql_fragment",
                "SELECT T.ID FROM " + table + " T");
    }

    private Derivation definition(
            String target, String annotation, String expression, String from) {
        String output = expression.replaceFirst("^CONST:", "");
        return new Derivation(
                target,
                List.of(),
                Map.of(
                        "p",
                        Map.of(
                                "BIZ_LABEL",
                                annotation,
                                "expression",
                                expression,
                                "sql_fragment",
                                "SELECT "
                                        + output
                                        + (from.isBlank()
                                                ? ""
                                                : " FROM " + from + " WHERE DT='batch'"))),
                Map.of());
    }

    private LineageGraph graph(List<Derivation> rows) {
        return new LineageGraph(
                List.of(
                        new LineageDocumentDO(
                                "1.0",
                                "label-values",
                                "synthetic.sql",
                                rows,
                                Map.of("business_line", "east"))),
                List.of(),
                sql);
    }

    private Set<String> names(LineageGraph graph, String root) {
        return ((List<?>) graph.business().catalog("", 0, 200, root).get("items"))
                .stream()
                        .map(value -> String.valueOf(((Map<?, ?>) value).get("name")))
                        .collect(Collectors.toSet());
    }
}
