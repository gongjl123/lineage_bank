package com.icbc.val.domain.model.lineage.query;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadPageDOTest {

    @Test
    public void testItemsWithImmutableInputCopy() throws Exception {
        var record = new LineageProjectionRecordDO("x", Map.of());
        var items = new ArrayList<>(List.of(record));
        var page = new LineageReadPageDO<>(2, 5, items);
        items.clear();
        Assert.assertEquals(1, page.items().size());
        Assert.assertEquals(2, page.total());
        Assert.assertEquals(5, page.offset());
    }
}
