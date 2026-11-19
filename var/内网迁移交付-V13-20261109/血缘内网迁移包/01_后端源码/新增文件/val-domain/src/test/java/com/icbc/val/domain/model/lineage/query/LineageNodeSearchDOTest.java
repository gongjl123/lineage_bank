package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageNodeSearchDOTest {

    @Test
    public void testConditionsWithLiteralSearchAndPaging() throws Exception {
        var json = new ObjectMapper();
        var search =
                new LineageNodeSearchDO(
                        "a_%!",
                        "table",
                        "S",
                        "S",
                        "defined",
                        "parent",
                        "east",
                        "APP",
                        "T",
                        "id",
                        List.of(new LineageNameMatchDO("APP", "S", "T", "ID")),
                        2,
                        20);
        Assert.assertEquals(
                search, json.readValue(json.writeValueAsBytes(search), LineageNodeSearchDO.class));
        Assert.assertEquals("%A!_!%!!%", search.pattern());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageNodeSearchDO(
                                "", "wrong", "", "", "all", "", "", "", "", "", List.of(), 0, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageNodeSearchDO(
                                "", "all", "", "", "all", "", "", "", "", "", List.of(), 0, 201));
    }
}
