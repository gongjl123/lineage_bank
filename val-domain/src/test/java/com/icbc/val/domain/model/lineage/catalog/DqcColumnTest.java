package com.icbc.val.domain.model.lineage.catalog;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DqcColumnTest {
    @Test
    public void testColumnRecord() {
        var column = new DqcColumn("col-1", "table-1", "ID", "标识", "v1");
        assertEquals("col-1", column.id());
        assertEquals("table-1", column.tableId());
        assertEquals("ID", column.englishName());
        assertEquals("标识", column.chineseName());
        assertEquals("v1", column.version());
    }
}
