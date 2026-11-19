package com.icbc.val.domain.model.lineage.query;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LineageQueryRecordSearchDOTest {
    @Test
    public void testSearchRecord() {
        var search = new LineageQueryRecordSearchDO("CODE_001", "ERROR", "search text");
        assertEquals("CODE_001", search.code());
        assertEquals("ERROR", search.severity());
        assertEquals("search text", search.searchText());
    }
}
