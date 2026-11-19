package com.icbc.val.infrastructure.lineage.sql;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class SqlSyntaxCompatibilityTest {
    @Test
    public void testUsesTheSameHiveDialectForBusinessLabelExpressions() {
        var parser = new DruidValueLineageDecider();
        String expression = "CASE WHEN A.NAME RLIKE '^银行' THEN '金融机构' ELSE '其他客户' END";
        var plan =
                parser.businessValuePlan(
                        Map.of(
                                "sql_fragment",
                                "SELECT "
                                        + expression
                                        + " AS BIZ_LABEL FROM S.A A DISTRIBUTE BY A.ID"),
                        expression,
                        java.util.List.of());
        Assert.assertEquals("case", plan.get("op"));
        Assert.assertTrue(plan.toString().contains("金融机构"));
        Assert.assertTrue(plan.toString().contains("其他客户"));
    }

    @Test
    public void testSupportsHivePartitionsDistributionAndRegexWithoutLosingTheOriginalSql() {
        var parser = new DruidValueLineageDecider();
        for (String sql :
                new String[] {
                    "INSERT OVERWRITE TABLE S.T PARTITION(pt_dt='${process_date}')",
                    "INSERT INTO TABLE S.T PARTITION(pt_dt='${process_date}')",
                    "INSERT OVERWRITE TABLE S.T PARTITION(pt_dt='${process_date}') SELECT A.X FROM S.A A"
                }) {
            var decision =
                    parser.assessLogic(
                            "S.T::PT_DT",
                            Map.of("sql_fragment", sql, "expression", "CONST:'${process_date}'"));
            Assert.assertEquals(sql, "static_partition", decision.reason());
            Assert.assertTrue(decision.suppliesTargetValue());
            Assert.assertFalse(decision.requiresReview());
        }
        for (String sql :
                new String[] {
                    "SELECT A.X AS OUT FROM S.A A DISTRIBUTE BY A.X SORT BY A.X DESC",
                    "SELECT CASE WHEN A.NAME RLIKE '^银行' THEN A.X ELSE A.Y END AS OUT FROM S.A A",
                    "INSERT OVERWRITE TABLE S.T PARTITION(pt_dt) SELECT A.X AS OUT,A.PT_DT FROM S.A A"
                }) {
            var decision =
                    parser.assessLogic(
                            "S.T::OUT", Map.of("sql_fragment", sql, "expression", "A.X"));
            Assert.assertTrue(sql, decision.suppliesTargetValue());
            Assert.assertFalse(sql, decision.requiresReview());
            Assert.assertEquals(sql, "hive", decision.dialect());
            var helper =
                    parser.assessLogic(
                            "S.T::OTHER", Map.of("sql_fragment", sql, "expression", "A.Z"));
            Assert.assertFalse(sql, helper.suppliesTargetValue());
        }
        for (String expression : new String[] {"X", "1", "CONST:1"}) {
            Assert.assertTrue(
                    parser.assessLogic(
                                    "S.T::X",
                                    Map.of(
                                            "sql_fragment",
                                            "INSERT OVERWRITE TABLE S.T PARTITION(pt_dt)",
                                            "expression",
                                            expression))
                            .requiresReview());
        }
    }

    @Test
    public void testNormalizesPostgresTimeZoneOnlyInCodeAndRetainsExpressionMatching() {
        String value =
                "(EXTRACT(EPOCH FROM TO_TIMESTAMP(T.Tx_Dttm, 'YYYY-MM-DD HH24:MI:SS.US') AT TIME ZONE 'UTC') * 1000)::bigint || T.Event_Id";
        var parser = new DruidValueLineageDecider();
        var decision =
                parser.assessLogic(
                        "EAST.T::JYXLH",
                        Map.of(
                                "sql_fragment",
                                "SELECT " + value + " AS JYXLH FROM S.T T",
                                "expression",
                                value));
        Assert.assertEquals("ast_matched", decision.status());
        Assert.assertTrue(decision.suppliesTargetValue());
        Assert.assertFalse(
                parser.assessLogic(
                                "EAST.T::OTHER",
                                Map.of(
                                        "sql_fragment",
                                        "SELECT " + value + " AS JYXLH FROM S.T T",
                                        "expression",
                                        value))
                        .suppliesTargetValue());
        Assert.assertTrue(
                parser.assessLogic(
                                "EAST.T::JYXLH",
                                Map.of(
                                        "sql_fragment",
                                        "SELECT " + value + " FROM S.T T",
                                        "expression",
                                        value))
                        .suppliesTargetValue());
        String call = "TO_TIMESTAMP(x, 'YYYY') AT TIME ZONE 'UTC'";
        Assert.assertEquals(
                "TIMEZONE('UTC', TO_TIMESTAMP(x, 'YYYY'))",
                SqlSyntaxCompatibility.normalizeTimeZone(call));
        Assert.assertEquals(
                "SELECT TIMEZONE('UTC', TO_TIMESTAMP(x, 'YYYY')), TIMEZONE('UTC', TO_TIMESTAMP(x, 'YYYY'))",
                SqlSyntaxCompatibility.normalizeTimeZone("SELECT " + call + ", " + call));
        for (String sql :
                new String[] {
                    null,
                    "SELECT 1",
                    "SELECT 'TO_TIMESTAMP(x) AT TIME ZONE ''UTC'''",
                    "-- " + call,
                    "/* nested /* " + call + " */ comment */ SELECT 1",
                    "$tag$" + call + "$tag$",
                    "$$" + call + "$$",
                    "SELECT \"AT TIME ZONE 'UTC'\"",
                    "SELECT `AT TIME ZONE 'UTC'`",
                    "x AT TIME ZONE 'UTC'",
                    "(x+1) AT TIME ZONE 'UTC'",
                    "pg_catalog." + call,
                    "$" + call,
                    call + "::text",
                    "TO_TIMESTAMP(x AT TIME ZONE 'UTC'",
                    "SELECT '$BATCHDATE'",
                    "SELECT 'escaped\\' AT TIME ZONE ''UTC'''"
                }) {
            Assert.assertEquals(sql, sql, SqlSyntaxCompatibility.normalizeTimeZone(sql));
        }
    }
}
