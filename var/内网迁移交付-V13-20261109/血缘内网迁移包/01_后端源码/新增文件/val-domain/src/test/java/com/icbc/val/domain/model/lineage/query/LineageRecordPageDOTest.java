package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageRecordPageDOTest {

    @Test
    public void testJsonWithImmutablePageAndCounters() throws Exception {
        var json = new ObjectMapper();
        var row = new LineageProjectionRecordDO("id", Map.of("id", "old"));
        var page =
                new LineageRecordPageDO(
                        4,
                        5,
                        1,
                        2,
                        1,
                        3,
                        List.of(new LineageProjectionRecordDO("id", row.detail())));
        Assert.assertEquals(
                page, json.readValue(json.writeValueAsBytes(page), LineageRecordPageDO.class));
        Assert.assertThrows(UnsupportedOperationException.class, () -> page.items().clear());
    }
}
