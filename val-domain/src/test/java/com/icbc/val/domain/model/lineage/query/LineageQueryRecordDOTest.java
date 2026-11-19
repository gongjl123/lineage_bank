package com.icbc.val.domain.model.lineage.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryRecordDOTest {

    @Test
    public void testWithDetailWithPreservedRecordIdentity() throws Exception {
        var json = new ObjectMapper();
        var row =
                new LineageQueryRecordDO(
                        "id",
                        "raw",
                        LineageRecordQueryDO.Kind.EVIDENCE,
                        3,
                        "s",
                        "t",
                        "sp",
                        "tp",
                        "code",
                        "INFO",
                        "text",
                        Map.of("id", "old"));
        Assert.assertEquals(
                row, json.readValue(json.writeValueAsBytes(row), LineageQueryRecordDO.class));
        Assert.assertEquals(
                "new", row.withDetail(Map.of("id", "new")).detail().get("id"));
    }
}
