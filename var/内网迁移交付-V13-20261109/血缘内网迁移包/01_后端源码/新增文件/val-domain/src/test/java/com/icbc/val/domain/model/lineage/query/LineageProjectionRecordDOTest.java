package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageProjectionRecordDOTest {

    @Test
    public void testDetail_WithMutableInputAndNullValue() throws Exception {
        var source = new LinkedHashMap<String, Object>();
                source.put("optional", null);
                var record = new LineageProjectionRecordDO("x", source);
                source.put("added", "value");
                Assert.assertFalse(record.detail().containsKey("added"));
                Assert.assertThrows(UnsupportedOperationException.class, () -> record.detail().put("x", 1));
    }
    @Test
    public void testJson_WithStoredDetail() throws Exception {
        var json = new ObjectMapper();
        var row = new LineageProjectionRecordDO("row", java.util.Map.of("id", "row"));
                Assert.assertEquals(row, json.readValue(json.writeValueAsBytes(row), LineageProjectionRecordDO.class));
    }

}
