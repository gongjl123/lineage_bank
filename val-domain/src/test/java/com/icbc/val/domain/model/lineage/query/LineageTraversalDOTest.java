package com.icbc.val.domain.model.lineage.query;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LineageTraversalDOTest {
    @Test
    public void testTraversalRecord() {
        var traversal = new LineageTraversalDO(5, 100, true, 50);
        assertEquals(5, traversal.depth());
        assertEquals(100, traversal.maxNodes());
        assertTrue(traversal.includeConstants());
        assertEquals(50, traversal.maxEdges());
    }

    @Test
    public void testTraversalWithDefaults() {
        var traversal = new LineageTraversalDO(0, 0, false, 0);
        assertEquals(0, traversal.depth());
        assertEquals(0, traversal.maxNodes());
        assertFalse(traversal.includeConstants());
        assertEquals(0, traversal.maxEdges());
    }
}
