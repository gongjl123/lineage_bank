package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.pagehelper.PageHelper;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.BatchFilter;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Window;
import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ImportHistoryPaginationTest {
    private final LineageHistoryMapper mapper = mock(LineageHistoryMapper.class);
    private final LineageImportHistoryTables tables = new LineageImportHistoryTables(name -> name);
    private final ImportHistoryReader history = new ImportHistoryReader(mapper, tables, new ObjectMapper());

    @Test
    public void testFileListCountsOnceAndPreservesNullableFields() {
        // given 已存在的批次返回一条缺少原始 schema 的文件记录
        String pattern = "%!_!%!!%";
        when(mapper.batchExists(tables, "batch")).thenReturn(1);
        when(mapper.totals(tables, "batch", pattern)).thenReturn(new HashMap<>(Map.of("total", 17, "bytes", 345L)));
        Map<String, Object> row = new HashMap<>(Map.of("item", 10));
        when(mapper.files(tables, "batch", pattern)).thenAnswer(invocation -> {
            var page = PageHelper.getLocalPage();
            assertEquals(2, page.getPageNum());
            assertEquals(10, page.getPageSize());
            assertFalse(page.isCount());
            return List.of(row);
        });
        // when 按含通配符的文件名查询第二页
        var result = history.files("batch", "_%!", new Window(2, 10));
        // then 复用一次汇总查询，保留空字段并清理分页状态
        assertEquals(17, result.get("total"));
        assertEquals(345L, result.get("bytes"));
        assertEquals(List.of(row), result.get("rows"));
        assertTrue(row.containsKey("originalSchema"));
        assertNull(row.get("originalSchema"));
        assertNull(PageHelper.getLocalPage());
        verify(mapper).totals(tables, "batch", pattern);
    }

    @Test
    public void testBatchQueryClearsPaginationAfterFailure() {
        // given 批次列表查询抛出指定异常
        var failure = new IllegalStateException("query failed");
        when(mapper.batches(eq(tables), any(), isNull())).thenAnswer(invocation -> {
            assertTrue(PageHelper.getLocalPage().isCount());
            assertEquals(Boolean.FALSE, PageHelper.getLocalPage().getReasonable());
            throw failure;
        });
        // when 读取批次第一页并捕获查询异常
        assertSame(failure, assertThrows(IllegalStateException.class, () -> history.batches(new Window(1, 10), BatchFilter.ALL)));
        // then 传播原异常、清理分页状态并跳过后续查询
        assertNull(PageHelper.getLocalPage());
        verify(mapper, never()).outcomes(any(), any());
    }
}
