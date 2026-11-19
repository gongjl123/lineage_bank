package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageProjectionQueryDOTest {
    private LineageProjectionQueryDO projection(
            LineageProjectionQueryDO.Kind kind,
            List<String> ids,
            String parent,
            List<String> sources,
            List<String> targets) {
        return new LineageProjectionQueryDO(kind, ids, parent, sources, targets, 0, 50);
    }

    @Test
    public void testConditionsWithBoundedRangesAndCompatibleKinds() throws Exception {
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.RELATION,
                                List.of(),
                                "",
                                List.of(),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.DEFINITION,
                                List.of(),
                                "",
                                List.of(),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.NODE,
                                List.of(),
                                "",
                                List.of("x"),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.DEFINITION,
                                List.of(),
                                "x",
                                List.of(),
                                List.of("x")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.DEFINITION,
                                List.of(),
                                "",
                                List.of("x"),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.NODE,
                                Collections.nCopies(201, "x"),
                                "",
                                List.of(),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.NODE,
                                List.of(" "),
                                "",
                                List.of(),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        projection(
                                LineageProjectionQueryDO.Kind.NODE,
                                List.of("x".repeat(4097)),
                                "",
                                List.of(),
                                List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageProjectionQueryDO(
                                LineageProjectionQueryDO.Kind.NODE,
                                null,
                                null,
                                null,
                                null,
                                -1,
                                10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageProjectionQueryDO(
                                LineageProjectionQueryDO.Kind.NODE,
                                null,
                                null,
                                null,
                                null,
                                0,
                                501));
        Assert.assertEquals(
                List.of("x"),
                projection(LineageProjectionQueryDO.Kind.NODE, List.of("x", "x"), null, null, null)
                        .ids());
    }

    @Test
    public void testJsonWithProjectionConditions() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var projection =
                new LineageProjectionQueryDO(
                        LineageProjectionQueryDO.Kind.RELATION,
                        List.of("relation"),
                        null,
                        List.of("column:A"),
                        List.of("column:B"),
                        3,
                        8);
        Assert.assertEquals(
                projection,
                json.readValue(json.writeValueAsBytes(projection), LineageProjectionQueryDO.class));
    }
}
