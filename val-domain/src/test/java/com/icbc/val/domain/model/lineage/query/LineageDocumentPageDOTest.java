package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentPageDOTest {

    @Test
    public void testItemsWithImmutableDocumentPage() throws Exception {
        var records =
                new ArrayList<>(
                        List.of(new LineageProjectionRecordDO("id", Map.of("filename", "a.json"))));
        var page = new LineageDocumentPageDO(1, 3, 0, records);
        records.clear();
        Assert.assertEquals(1, page.items().size());
        Assert.assertEquals(3, page.allTotal());
        Assert.assertThrows(UnsupportedOperationException.class, () -> page.items().clear());
    }
}
