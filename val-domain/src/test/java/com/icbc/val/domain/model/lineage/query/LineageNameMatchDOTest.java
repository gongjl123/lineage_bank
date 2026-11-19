package com.icbc.val.domain.model.lineage.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Map;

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
