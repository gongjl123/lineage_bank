package com.icbc.val.domain.model.lineage.repository;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class LineageImportHistoryTest {
    @Test
    public void testWindowAcceptsEachSupportedPageSize() {
        for (int size : List.of(10, 20, 30, 40, 50, 100)) {
            var first = new LineageImportHistory.Window(1, size);
            Assert.assertEquals(size, first.size());
            Assert.assertEquals(0, first.offset());
            Assert.assertEquals(size, new LineageImportHistory.Window(2, size).offset());
        }
    }

    @Test
    public void testWindowAtMaximumPage() {
        var page = new LineageImportHistory.Window(10000000, 100);
        Assert.assertEquals(10_000_000, page.page());
        Assert.assertEquals(999_999_900, page.offset());
    }

    @Test
    public void testWindowRejectsOutOfRangePages() {
        Assert.assertThrows(IllegalArgumentException.class, () -> new LineageImportHistory.Window(0, 10));
        Assert.assertThrows(IllegalArgumentException.class, () -> new LineageImportHistory.Window(10_000_001, 50));
    }

    @Test
    public void testWindowRejectsUnsupportedPageSizes() {
        for (int size : List.of(0, 15, 60, 101)) {
            Assert.assertThrows(IllegalArgumentException.class, () -> new LineageImportHistory.Window(1, size));
        }
    }

    @Test
    public void testOriginalPreservesFileIdentityAndByteSize() {
        var original = new LineageImportHistory.Original(3, "sample.json", 5_000_000_000L, "digest");
        Assert.assertEquals(3, original.item());
        Assert.assertEquals("sample.json", original.name());
        Assert.assertEquals(5_000_000_000L, original.size());
        Assert.assertEquals("digest", original.digest());
    }
}
