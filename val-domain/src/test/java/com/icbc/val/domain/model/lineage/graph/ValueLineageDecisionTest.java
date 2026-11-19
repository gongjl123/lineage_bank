package com.icbc.val.domain.model.lineage.graph;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class ValueLineageDecisionTest {
    @Test
    public void testRequiresReviewOnlyFallbackNeedsReviewAndMapPreservesDecision() {
        var fallback = new ValueLineageDecision(false, "fallback", "无法确认", "postgresql");
        assertFalse(fallback.suppliesTargetValue());
        assertEquals("fallback", fallback.status());
        assertEquals("无法确认", fallback.reason());
        assertEquals("postgresql", fallback.dialect());
        assertTrue(fallback.requiresReview());
        assertEquals(
                Map.of(
                        "supplies_target_value",
                        false,
                        "status",
                        "fallback",
                        "reason",
                        "无法确认",
                        "dialect",
                        "postgresql",
                        "requires_review",
                        true),
                fallback.toMap());
        assertTrue(fallback.correction().isEmpty());
        var proven = new ValueLineageDecision(true, "proven", "直接取值", "oracle");
        assertTrue(proven.suppliesTargetValue());
        assertEquals("proven", proven.status());
        assertEquals("直接取值", proven.reason());
        assertEquals("oracle", proven.dialect());
        assertFalse(proven.requiresReview());
        assertTrue((Boolean) proven.toMap().get("supplies_target_value"));
        assertFalse((Boolean) proven.toMap().get("requires_review"));
    }

    @Test
    public void testCorrectionCopiesInputAndNormalizesNull() {
        var input = new HashMap<String, Object>();
        input.put("ref", "S.T::ID");
        var result = new ValueLineageDecision(true, "proven", "直接取值", "oracle", input);
        input.put("ref", "changed");
        assertEquals(Map.of("ref", "S.T::ID"), result.correction());
        assertThrows(
                UnsupportedOperationException.class,
                () -> result.correction().put("ref", "changed"));
        assertTrue(
                new ValueLineageDecision(false, "fallback", "未知", "", null).correction().isEmpty());
    }
}
