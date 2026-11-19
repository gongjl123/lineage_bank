package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

@RunWith(MockitoJUnitRunner.class)
public class LineagePublicationBudgetTest {
    @Test
    public void testCandidateCombinesExistingSizesWithNewDocumentsWithoutChangingSource() {
        var budget =
                new LineagePublicationBudget(
                        new LineagePublicationLimitsDO(1, 4096, 1, 1, 1), () -> 0);
        var catalog = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        var existing = document("old");
        budget.loaded(
                new LineagePublicationInputDO(
                        new LoadedState(
                                new DatabaseRevision("source", 1, 1, 1, "published"),
                                List.of(existing),
                                catalog),
                        Map.of("old", new LineagePublicationSizeDO(1, 100, 0, 0))));
        var source = Map.of("old", existing);
        var working = budget.workingCopy(source);
        budget.candidate(working);
        working.put("new", document("new"));
        Assert.assertThrows(
                LineagePublicationLimitException.class, () -> budget.candidate(working));
        Assert.assertEquals(1, source.size());
        working.remove("old");
        budget.candidate(working);
        budget.candidate(working); // 已测量的新文档复用结果。
    }

    @Test
    public void testInputUsesUtf8BytesAndCalculationDeadline() {
        AtomicLong clock = new AtomicLong();
        var budget =
                new LineagePublicationBudget(
                        new LineagePublicationLimitsDO(2, 3, 1, 1, 1), clock::get);
        budget.input("中");
        Assert.assertThrows(LineagePublicationLimitException.class, () -> budget.input("a"));
        clock.set(1000000000);
        Assert.assertThrows(LineagePublicationLimitException.class, budget::checkpoint);
    }

    @Test
    public void testStatisticsAreComputedOncePerView() {
        var budget = new LineagePublicationBudget(LineagePublicationLimitsDO.defaults(), () -> 0);
        Map<String, Object> raw = Map.of("tables", 2);
        Assert.assertSame(raw, budget.statistics(true, () -> raw));
        Assert.assertSame(
                raw,
                budget.statistics(
                        true,
                        () -> {
                            throw new AssertionError("recomputed");
                        }));
        Assert.assertEquals(
                Map.of("tables", 1), budget.statistics(false, () -> Map.of("tables", 1)));
    }

    private LineageStoredDocumentDO document(String id) {
        return new LineageStoredDocumentDO(
                id,
                "EAST",
                id + ".json",
                "hash",
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),
                new LineageDocumentDO("1.0", id, "a.sql", List.of(), Map.of()),
                List.of(),
                Instant.EPOCH);
    }
}
