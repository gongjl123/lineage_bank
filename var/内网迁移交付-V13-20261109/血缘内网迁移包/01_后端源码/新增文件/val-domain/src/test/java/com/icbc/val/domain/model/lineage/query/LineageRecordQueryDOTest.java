package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageRecordQueryDOTest {

    @Test
    public void testConditionsWithScopeBoundsAndLiteralSearch() throws Exception {
        var q =
                new LineageRecordQueryDO(
                        LineageRecordQueryDO.Kind.EVIDENCE,
                        "mapped",
                        "table:S.A",
                        "",
                        "",
                        " X_%! ",
                        "",
                        "",
                        3,
                        10);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Assert.assertEquals(
                q, json.readValue(json.writeValueAsBytes(q), LineageRecordQueryDO.class));
        Assert.assertEquals("%x!_!%!!%", q.pattern());
        Assert.assertEquals(
                "%X%",
                new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.ISSUE,
                                "raw",
                                "",
                                "",
                                "",
                                "x",
                                "",
                                "",
                                0,
                                1)
                        .pattern());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageRecordQueryDO(null, "raw", "", "", "", "", "", "", 0, 1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.ISSUE,
                                "bad",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.EVIDENCE,
                                "raw",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.DEFINITION,
                                "raw",
                                "id",
                                "source",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.ISSUE,
                                "raw",
                                "id",
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.ISSUE,
                                "raw",
                                "",
                                "",
                                "",
                                "x".repeat(201),
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.EVIDENCE,
                                "raw",
                                "x".repeat(4097),
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.STATS,
                                "raw",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                1,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.MAPPING_STATUS,
                                "raw",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                0,
                                1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageRecordQueryDO(
                                LineageRecordQueryDO.Kind.DEFINITION,
                                "raw",
                                "id",
                                "",
                                "",
                                "",
                                "CODE",
                                "",
                                0,
                                1));
    }
}
