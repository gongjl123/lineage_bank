package com.icbc.val.app.api.impl.lineage.converter;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.app.api.impl.lineage.converter.LineagePages;
import org.junit.Test;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LineagePagesTest {
    @Test
    public void testEmptyAndLastPagesKeepTheRequestedWindowAndFullTotal() {
        var last = LineagePages.of(211L, 200L, 200, java.util.Collections.nCopies(11, "row"));
        Assert.assertEquals(211, last.getTotalNum());
        Assert.assertEquals(2, last.getPageNum());
        Assert.assertEquals(200, last.getPageSize());
        Assert.assertEquals(11, last.getSize());
        Assert.assertEquals(2, last.getPages());
        var beyond = LineagePages.of(211L, 400L, 200, List.of());
        Assert.assertEquals(211, beyond.getTotalNum());
        Assert.assertEquals(3, beyond.getPageNum());
        Assert.assertEquals(0, beyond.getSize());
        Assert.assertEquals(0, LineagePages.of(null, null, 50, null).getPages());
        Assert.assertThrows(
                IllegalArgumentException.class, () -> LineagePages.of(-1L, 0L, 20, List.of()));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> LineagePages.validate(-1, 20, 200));
    }
}
