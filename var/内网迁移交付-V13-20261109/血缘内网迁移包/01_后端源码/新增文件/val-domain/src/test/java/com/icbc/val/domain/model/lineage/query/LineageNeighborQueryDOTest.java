package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageNeighborQueryDOTest {

    @Test
    public void testConditionsWithValidLevelDirectionAndWindow() throws Exception {
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageNeighborQueryDO(List.of(), "table", "both", false, 0, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageNeighborQueryDO(List.of("x"), null, "both", false, 0, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageNeighborQueryDO(List.of("x"), "table", "wrong", false, 0, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageNeighborQueryDO(List.of("x"), "column", "upstream", true, -1, 10));
    }

    @Test
    public void testJsonWithDirectionAndSelfOptions() throws Exception {
        var json = new ObjectMapper();
        var neighbors =
                new LineageNeighborQueryDO(List.of("table:A"), "table", "upstream", true, 5, 12);
        Assert.assertEquals(
                neighbors,
                json.readValue(json.writeValueAsBytes(neighbors), LineageNeighborQueryDO.class));
        var self =
                new LineageNeighborQueryDO(
                        List.of("column:A::ID"), "column", "both", true, true, 0, 20);
        Assert.assertTrue(self.includeSelf());
        Assert.assertFalse(self.valueOnly());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageNeighborQueryDO(
                                List.of("table:A"), "table", "both", true, true, 0, 20, true));
    }
}
