package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageNameMatchDOTest {

    @Test
    public void testJsonWithSeparateIdentityComponents() throws Exception {
        var json = new ObjectMapper();
        var value = new LineageNameMatchDO("APP", "S", "T", "ID");
        Assert.assertEquals(
                json.valueToTree(
                        Map.of("application", "APP", "schema", "S", "table", "T", "column", "ID")),
                json.valueToTree(value));
    }
}
