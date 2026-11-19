package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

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
                        java.util.Map.of("id", "old"));
        Assert.assertEquals(
                row, json.readValue(json.writeValueAsBytes(row), LineageQueryRecordDO.class));
        Assert.assertEquals(
                "new", row.withDetail(java.util.Map.of("id", "new")).detail().get("id"));
    }
}
