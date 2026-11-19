package com.icbc.val.domain.model.lineage;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class LineageDocumentIdsTest {
    @Test
    public void testConstructorCopiesIdsAndKeepsOrderAndDuplicates() {
        var input = new ArrayList<>(List.of("b", "a", "b"));
        var result = new LineageDocumentIds(input);
        input.clear();
        assertEquals(List.of("b", "a", "b"), result.ids());
        assertThrows(UnsupportedOperationException.class, () -> result.ids().add("c"));
        assertTrue(new LineageDocumentIds(List.of()).ids().isEmpty());
    }

    @Test
    public void testConstructorRejectsNullListAndNullIds() {
        assertThrows(NullPointerException.class, () -> new LineageDocumentIds(null));
        assertThrows(
                NullPointerException.class, () -> new LineageDocumentIds(Arrays.asList("a", null)));
    }
}
