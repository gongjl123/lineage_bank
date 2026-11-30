package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ReadinessFreshnessIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private LineageRepository repository() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                source, "sqlite", "");
    }

    private LineageServiceImpl store(LineageRepository repository, AtomicLong nanos) {
        return new LineageServiceImpl(
                repository,
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator()),
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty(),
                nanos::get);
    }

    @Test
    public void
            testEqualCachedRevisionsExpireAndSuccessfulCheckRecoversWithoutDatabaseCallsFromProbe()
                    throws Exception {
        LineageRepository repository =
                mock(
                        LineageRepository.class,
                        org.mockito.AdditionalAnswers.delegatesTo(repository()));
        AtomicLong clock = new AtomicLong();
        try (LineageServiceImpl store = store(repository, clock)) {
            store.configureReadinessLimits(30000);
            clearInvocations(repository);
            clock.set(TimeUnit.MILLISECONDS.toNanos(29999));
            assertTrue((Boolean) wire(store.clusterStatus()).get("ready"));
            clock.set(TimeUnit.MILLISECONDS.toNanos(30000));
            var expired = wire(store.clusterStatus());
            assertFalse((Boolean) expired.get("stale"));
            assertEquals("", expired.get("refreshError"));
            assertTrue((Boolean) expired.get("checkExpired"));
            assertFalse((Boolean) expired.get("ready"));
            assertEquals("check_expired", expired.get("readinessReason"));
            assertEquals(30000L, ((Number) expired.get("checkAgeMillis")).longValue());
            verifyZeroInteractions(repository);
            assertFalse(store.refreshIfChanged());
            assertTrue((Boolean) wire(store.clusterStatus()).get("ready"));
            assertEquals(
                    0L, ((Number) wire(store.clusterStatus()).get("checkAgeMillis")).longValue());
        }
    }

    @Test
    public void testHangingRefreshCannotBlockProbeOrKeepOldSuccessFresh() throws Exception {
        LineageRepository actual = repository();
        LineageRepository repository =
                mock(LineageRepository.class, org.mockito.AdditionalAnswers.delegatesTo(actual));
        AtomicLong clock = new AtomicLong();
        CountDownLatch entered = new CountDownLatch(1);
CountDownLatch release = new CountDownLatch(1);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (LineageServiceImpl store = store(repository, clock)) {
            var previous = store.snapshot();
            doAnswer(
                            call -> {
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("test release timed out");
                                }
                                return actual.revision();
                            })
                    .when(repository)
                    .revision();
            Future<?> refresh = executor.submit(store::scheduledRefresh);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            clock.set(TimeUnit.MILLISECONDS.toNanos(89_999));
            assertTrue(store.clusterStatus().ready());
            clock.set(TimeUnit.MILLISECONDS.toNanos(90_000));
            assertFalse((Boolean) wire(store.clusterStatus()).get("ready"));
            assertSame(previous, store.snapshot());
            assertFalse(refresh.isDone());
            release.countDown();
            refresh.get(5, TimeUnit.SECONDS);
            assertTrue((Boolean) wire(store.clusterStatus()).get("ready"));
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testDirectFailurePreservesSuccessfulCheckTimestampAndRecoveryClearsSanitizedError()
            throws Exception {
        LineageRepository actual = repository();
        LineageRepository repository =
                mock(LineageRepository.class, org.mockito.AdditionalAnswers.delegatesTo(actual));
        AtomicLong clock = new AtomicLong();
        try (LineageServiceImpl store = store(repository, clock)) {
            Object last = wire(store.clusterStatus()).get("lastCheckedAt");
            clock.set(TimeUnit.SECONDS.toNanos(2));
            doThrow(new LineageStorageException("private driver details"))
                    .when(repository)
                    .revision();
            assertThrows(LineageStorageException.class, store::refreshIfChanged);
            assertEquals(last, wire(store.clusterStatus()).get("lastCheckedAt"));
            assertEquals("refresh_failed", wire(store.clusterStatus()).get("readinessReason"));
            assertFalse((Boolean) wire(store.clusterStatus()).get("ready"));
            assertFalse(wire(store.clusterStatus()).toString().contains("private driver details"));
            doAnswer(call -> actual.revision()).when(repository).revision();
            store.scheduledRefresh();
            assertTrue((Boolean) wire(store.clusterStatus()).get("ready"));
            assertEquals("", wire(store.clusterStatus()).get("refreshError"));
            clock.set(0); // A non-monotonic clock is rejected conservatively as well.
            assertTrue((Boolean) wire(store.clusterStatus()).get("checkExpired"));
        }
    }

    @Test
    public void testInvalidFreshnessConfigurationFailsValidation() throws Exception {
        try (LineageServiceImpl store = store(repository(), new AtomicLong())) {
            assertThrows(IllegalArgumentException.class, () -> store.configureReadinessLimits(0));
            assertThrows(
                    IllegalArgumentException.class, () -> store.configureReadinessLimits(3600001));
            store.configureReadinessLimits(1000);
        }
    }

    /** Compare the HTTP representation, including numeric JSON types, with the legacy assertions. */
    private static java.util.Map<String, Object> wire(Object value) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            return mapper.readValue(
                    mapper.writeValueAsBytes(value),
                    new com.fasterxml.jackson.core.type.TypeReference<
                            java.util.Map<String, Object>>() {});
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }
}
