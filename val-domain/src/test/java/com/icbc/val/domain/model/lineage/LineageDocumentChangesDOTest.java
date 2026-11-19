package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;

import java.util.AbstractList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class LineageDocumentChangesDOTest {
    @Test
    public void testDeferredDocumentsRemainLazyUntilPublicationReadsThem() {
        AtomicInteger reads = new AtomicInteger();
        List<LineageStoredDocumentDO> deferred =
                new AbstractList<>() {
                    @Override
                    public LineageStoredDocumentDO get(int index) {
                        reads.incrementAndGet();
                        throw new IllegalStateException(
                                "Publication has not opened the document source");
                    }

                    @Override
                    public int size() {
                        return 100_000;
                    }
                };
        var changes =
                new LineageDocumentChangesDO(deferred, List.of("removed-first", "removed-next"));
        Assert.assertEquals(0, reads.get());
        Assert.assertEquals(List.of("removed-first", "removed-next"), changes.removedDocuments());
        Assert.assertEquals(100_000, changes.changedDocuments().size());
        Assert.assertThrows(IllegalStateException.class, () -> changes.changedDocuments().get(0));
        Assert.assertEquals(1, reads.get());
    }
}
