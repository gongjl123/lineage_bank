package com.icbc.val.infrastructure.lineage.sql;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class DruidBusinessScopeIntegrationTest {
    private final DruidValueLineageDecider sql = new DruidValueLineageDecider();

    @Test
    public void testAcceptsOnlySameAliasSingleProjectionPassthrough() {
        for (String statement :
                List.of(
                        "SELECT T.X FROM S.ODS T",
                        "SELECT T.X AS X FROM S.ODS T WHERE T.DT='20261024'",
                        "select t.x from s.ods t",
                        "SELECT \"T\".\"X\" FROM \"S\".\"ODS\" \"T\"")) {
            String expression;
            if (statement.contains("\"T\"")) {
                expression = "\"T\".\"X\"";
            } else {
                expression = statement.startsWith("select") ? "t.x" : "T.X";
            }
            Map<String, Object> logic =
                    Map.of(
                            "sql_fragment",
                            statement,
                            "expression",
                            expression,
                            "YWGSBM",
                            "T.YWGSBM");
            Assert.assertEquals(
                    statement, "S.ODS::YWGSBM", sql.businessReference(logic, "T.YWGSBM"));
            Assert.assertTrue(
                    statement, sql.provesBusinessPassthrough(logic, "S.ODS::X", "S.ODS::YWGSBM"));
        }
        Assert.assertEquals("保函", sql.businessLiteral("'保函'"));
        Assert.assertEquals("It's", sql.businessLiteral("'It''s'"));
        Assert.assertEquals("", sql.businessLiteral("T.YWGSBM"));
        Assert.assertEquals("", sql.businessLiteral("CASE WHEN X=1 THEN '保函' ELSE '信用证' END"));
    }

    @Test
    public void testRejectsAmbiguousComplexOrIncompleteProofs() {
        for (String statement :
                List.of(
                        "SELECT T.X FROM S.ODS T JOIN S.Z Z ON T.ID=Z.ID",
                        "SELECT T.X FROM S.ODS T WHERE Z.ID=1",
                        "SELECT T.X,T.Y FROM S.ODS T",
                        "SELECT MAX(T.X) FROM S.ODS T",
                        "SELECT T.X FROM S.ODS T GROUP BY T.X",
                        "SELECT DISTINCT T.X FROM S.ODS T",
                        "SELECT T.X FROM S.ODS T QUALIFY T.X=1",
                        "SELECT T.X FROM S.ODS T WINDOW W AS (ORDER BY T.X)",
                        "SELECT T.X FROM (SELECT X FROM S.ODS) T",
                        "SELECT T.X FROM S.ODS T WHERE EXISTS (SELECT 1 FROM S.Z Z)",
                        "SELECT T.X FROM S.ODS T ORDER BY SUM(T.Y) OVER ()",
                        "WITH Q AS (SELECT X FROM S.Z) SELECT T.X FROM S.ODS T",
                        "SELECT T.X FROM S.ODS T UNION ALL SELECT T.X FROM S.ODS T",
                        "SELECT T.X FROM S.ODS T; SELECT 1",
                        "INSERT INTO S.ORG SELECT T.X FROM S.ODS T",
                        "UPDATE S.ORG SET X=1",
                        "T.X FROM S.ODS T",
                        "SELECT (",
                        "")) {
            Assert.assertFalse(
                    statement,
                    sql.provesBusinessPassthrough(
                            Map.of(
                                    "sql_fragment",
                                    statement,
                                    "expression",
                                    "T.X",
                                    "YWGSBM",
                                    "T.YWGSBM"),
                            "S.ODS::X",
                            "S.ODS::YWGSBM"));
        }
        for (String value : List.of("T.X+1", "COALESCE(T.X,'')", "X", "Z.X", "T.Y")) {
            Assert.assertFalse(
                    value,
                    sql.provesBusinessPassthrough(
                            Map.of(
                                    "sql_fragment",
                                    "SELECT T.X FROM S.ODS T",
                                    "expression",
                                    value,
                                    "YWGSBM",
                                    "T.YWGSBM"),
                            "S.ODS::X",
                            "S.ODS::YWGSBM"));
        }
        Assert.assertFalse(
                sql.provesBusinessPassthrough(
                        Map.of(
                                "sql_fragment",
                                "SELECT T.X FROM S.ODS T",
                                "expression",
                                "T.X",
                                "YWGSBM",
                                "Z.YWGSBM"),
                        "S.ODS::X",
                        "S.ODS::YWGSBM"));
        Assert.assertFalse(
                sql.provesBusinessPassthrough(
                        Map.of(
                                "sql_fragment",
                                "SELECT T.X FROM S.ODS T",
                                "expression",
                                "T.X",
                                "YWGSBM",
                                "T.YWGSBM"),
                        "S.OTHER::X",
                        "S.ODS::YWGSBM"));
    }

    @Test
    public void testResolvesLabelsByPhysicalAliasWithoutClaimingJoinProof() {
        Map<String, Object> logic =
                Map.of("sql_fragment", "SELECT T.X FROM S.ODS T JOIN S.Z Z ON T.ID=Z.ID");
        Assert.assertEquals("S.ODS::YWGSBM", sql.businessReference(logic, "T.YWGSBM"));
        Assert.assertEquals("S.Z::YWGSBM", sql.businessReference(logic, "Z.YWGSBM"));
        Assert.assertEquals("", sql.businessReference(logic, "Q.YWGSBM"));
        Assert.assertEquals("", sql.businessReference(logic, "YWGSBM"));
        Assert.assertEquals("", sql.businessReference(logic, "T.*"));
        Assert.assertEquals(
                "",
                sql.businessReference(
                        Map.of("sql_fragment", "SELECT T.X FROM S.ODS T JOIN S.Z T ON 1=1"),
                        "T.YWGSBM"));
        Assert.assertEquals(
                "",
                sql.businessReference(
                        Map.of("sql_fragment", "SELECT T.X FROM (SELECT X FROM S.ODS) T"),
                        "T.YWGSBM"));
        Assert.assertEquals("", sql.businessReference(Map.of(), "T.YWGSBM"));
    }
}
