package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.pagehelper.PageHelper;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Window;
import com.icbc.val.infrastructure.entity.ImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ImportHistoryPaginationTest {
    private final LineageHistoryMapper mapper = mock(LineageHistoryMapper.class);
    private final ImportHistoryTables tables = new ImportHistoryTables(name -> name);
    private final ImportHistoryReader history = new ImportHistoryReader(mapper, tables, new ObjectMapper());

    @Test
    public void testFileListCountsOnceAndPreservesNullableFields() {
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
        var result = history.files("batch", "_%!", new Window(2, 10));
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
        var failure = new IllegalStateException("query failed");
        when(mapper.batches(tables)).thenAnswer(invocation -> {
            assertTrue(PageHelper.getLocalPage().isCount());
            assertEquals(Boolean.FALSE, PageHelper.getLocalPage().getReasonable());
            throw failure;
        });
        assertSame(failure, assertThrows(IllegalStateException.class, () -> history.batches(new Window(1, 10))));
        assertNull(PageHelper.getLocalPage());
        verify(mapper, never()).outcomes(any(), any());
    }
}
