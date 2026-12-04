package com.icbc.val.domain.model.lineage.repository;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class LineageImportHistoryTest {
    @Test
    public void testBatchFilterPreservesTimeBoundsAndApplicationRoles() {
        // given 同一批从 A 导入，整批更正为 B
        long start = 100L;
        long end = 200L;
        // when 构建包含起止时间和批次结果的筛选条件
        var filter = new LineageImportHistory.BatchFilter(start, end, "A", "B", "succeeded", " 张 ");
        // then 保留毫秒边界、导入时应用、当前归属和批次状态
        Assert.assertEquals(Long.valueOf(start), filter.submittedFrom());
        Assert.assertEquals(Long.valueOf(end), filter.submittedBefore());
        Assert.assertEquals("A", filter.importApplication());
        Assert.assertEquals("B", filter.currentApplication());
        Assert.assertEquals("张", filter.importUser());
        Assert.assertEquals("succeeded", filter.status());
    }

    @Test
    public void testBatchFilterRejectsInvalidRangesAndUnknownResults() {
        // given 相等的区间端点和文件级结果
        long boundary = 100L;
        String fileResult = "duplicate";
        // when 构造无效的时间或批次结果条件
        var rangeError = Assert.assertThrows(IllegalArgumentException.class,
                () -> new LineageImportHistory.BatchFilter(boundary, boundary, null, null, null));
        var statusError = Assert.assertThrows(IllegalArgumentException.class,
                () -> new LineageImportHistory.BatchFilter(null, null, null, null, fileResult));
        // then 拒绝查询并区分两类参数错误
        Assert.assertEquals("导入时间范围无效", rangeError.getMessage());
        Assert.assertEquals("批次结果无效", statusError.getMessage());
    }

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
