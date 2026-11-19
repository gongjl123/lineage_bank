 package com.icbc.val.domain.model.lineage;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LineageDocumentIdentityDOTest {
    @Test
    public void testIdentityRecord() {
        var identity = new LineageDocumentIdentityDO("doc-1", "east", "test.sql", "abc123");
        assertEquals("doc-1", identity.id());
        assertEquals("east", identity.line());
        assertEquals("test.sql", identity.filename());
        assertEquals("abc123", identity.hash());
    }
}
