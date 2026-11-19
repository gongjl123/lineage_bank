package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageBusinessQueryDOTest {

    @Test
    public void testConditionsWithBusinessScopeAndSearch() throws Exception {
        var query =
                new LineageBusinessQueryDO(
                        "mapped", "id", "业务", LineageBusinessQueryDO.Purpose.FIELD, "proven");
        Assert.assertEquals("both", query.direction());
        Assert.assertEquals(
                "",
                new LineageBusinessQueryDO(
                                "raw",
                                null,
                                "业务",
                                LineageBusinessQueryDO.Purpose.SEARCH,
                                "legacy",
                                "downstream")
                        .root());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageBusinessQueryDO(
                                "mapped",
                                "",
                                "业务",
                                LineageBusinessQueryDO.Purpose.FIELD,
                                "proven"));
    }
}
