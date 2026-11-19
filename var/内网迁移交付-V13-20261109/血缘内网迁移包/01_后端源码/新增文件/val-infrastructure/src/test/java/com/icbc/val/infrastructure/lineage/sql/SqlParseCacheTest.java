package com.icbc.val.infrastructure.lineage.sql;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

@RunWith(MockitoJUnitRunner.class)
public class SqlParseCacheTest {
    @Test
    public void testEvictsLeastRecentlyUsedEntriesAndBoundsSqlText() {
        AtomicInteger parses = new AtomicInteger();
        Function<String, Integer> parse = sql -> parses.incrementAndGet();
        SqlParseCache<Integer> cache = new SqlParseCache<>(2, 100);
        int first = cache.get("a", parse);
        cache.get("b", parse);
        Assert.assertEquals(first, cache.get("a", parse).intValue());
        cache.get("c", parse);
        Assert.assertEquals(first, cache.get("a", parse).intValue());
        cache.get("b", parse);
        Assert.assertEquals(4, parses.get());
        SqlParseCache<Integer> textBound = new SqlParseCache<>(100, 3);
        textBound.get("aa", parse);
        textBound.get("bb", parse);
        int before = parses.get();
        textBound.get("aa", parse);
        Assert.assertEquals(before + 1, parses.get());
        textBound.get("oversized", parse);
        textBound.get("oversized", parse);
        Assert.assertEquals(before + 3, parses.get());
        SqlParseCache<Integer> disabled = new SqlParseCache<>(0, 100);
        Assert.assertNotEquals(disabled.get("same", parse), disabled.get("same", parse));
        Assert.assertThrows(IllegalArgumentException.class, () -> new SqlParseCache<>(-1, 10));
        Assert.assertThrows(IllegalArgumentException.class, () -> new SqlParseCache<>(1, -1));
    }

    @Test
    public void testParsesOutsideLockAndReusesThePublishedResultDuringConcurrentMisses()
            throws Exception {
        SqlParseCache<Object> cache = new SqlParseCache<>(2, 100);
        CountDownLatch parsing = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Function<String, Object> parser =
                    sql -> {
                        parsing.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) {
                                throw new AssertionError("parser blocked");
                            }
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        }
                        return new Object();
                    };
            Future<Object> first = workers.submit(() -> cache.get("same", parser));
            Future<Object> second = workers.submit(() -> cache.get("same", parser));
            Assert.assertTrue(parsing.await(5, TimeUnit.SECONDS));
            release.countDown();
            Assert.assertSame(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }
}
