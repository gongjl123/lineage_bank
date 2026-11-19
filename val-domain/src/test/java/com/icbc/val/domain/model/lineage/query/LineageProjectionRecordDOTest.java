package com.icbc.val.domain.model.lineage.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.LinkedHashMap;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageProjectionRecordDOTest {

    @Test
    public void testDetailWithMutableInputAndNullValue() throws Exception {
        var source = new LinkedHashMap<String, Object>();
        source.put("optional", null);
        var record = new LineageProjectionRecordDO("x", source);
        source.put("added", "value");
        Assert.assertFalse(record.detail().containsKey("added"));
        Assert.assertThrows(UnsupportedOperationException.class, () -> record.detail().put("x", 1));
    }

    @Test
    public void testJsonWithStoredDetail() throws Exception {
        var json = new ObjectMapper();
        var row = new LineageProjectionRecordDO("row", Map.of("id", "row"));
        Assert.assertEquals(
                row, json.readValue(json.writeValueAsBytes(row), LineageProjectionRecordDO.class));
    }
}
