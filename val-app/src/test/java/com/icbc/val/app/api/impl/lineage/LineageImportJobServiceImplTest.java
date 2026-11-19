package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import com.icbc.val.api.lineage.LineageImportJobNotFoundException;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Configuration;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageImportJobServiceImplTest {
    @Mock private LineageServiceImpl store;
    @Mock private LineageRepository repository;
    @Mock private LineageFileRepository contents;
    private SharedRecordFixture records;
    private LineageImportJobServiceImpl jobs;

    @Before
    public void setUp() {
        records = new SharedRecordFixture(repository);
        when(store.repository()).thenReturn(repository);
        when(repository.fileContents()).thenReturn(contents);
        jobs = new LineageImportJobServiceImpl(store);
    }

    @After
    public void tearDown() {
        jobs.close();
    }

    @Test
    public void testCloseFinishesWorkerBeforeSpringClosesHostResources() throws Exception {
        jobs.close();
        var source = mock(DataSource.class, withSettings().extraInterfaces(AutoCloseable.class));
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(HostBeans.class, () -> new HostBeans(source, repository, store));
        context.register(ShutdownContext.class);
        context.refresh();
        jobs = context.getBean(LineageImportJobServiceImpl.class);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(
                        call -> {
                            entered.countDown();
                            Assert.assertTrue(release.await(5, TimeUnit.SECONDS));
                            ((Consumer<ImportProgress>) call.getArgument(2))
                                    .accept(new ImportProgress("writing", 1, 1, "", "complete"));
                            return LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        jobs.submitWithId("finishing", input(), false, ignored -> {});
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        var stopped =
                new FutureTask<Void>(
                        () -> {
                            context.close();
                            return null;
                        });
        var closer = new Thread(stopped);
        closer.start();
        try {
            awaitClosing();
            Assert.assertThrows(IllegalStateException.class, () -> jobs.submit(input(), false));
            Assert.assertFalse(stopped.isDone());
        } finally {
            release.countDown();
        }
        stopped.get(5, TimeUnit.SECONDS);
        Assert.assertEquals("succeeded", jobs.get("finishing").status());
        var order = inOrder(store, repository, source);
        order.verify(store).endOperation();
        order.verify(repository).close();
        order.verify((AutoCloseable) source).close();
        jobs.close();
    }

    @Test
    public void testCloseInterruptsWorkerAndRetainsInputForRecovery() throws Exception {
        var entered = interruptibleImport();
        var callbacks = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(
                        call -> {
                            LineageSharedRecordDO previous = call.getArgument(0);
                            Map<String, Object> state = call.getArgument(1);
                            if ("reconciling".equals(state.get("status"))) {
                                Assert.assertFalse(Thread.currentThread().isInterrupted());
                            }
                            return records.put(previous.kind(), previous.id(), state);
                        })
                .when(repository)
                .updateSharedRecord(any(), anyMap(), anyBoolean(), anyLong(), anyLong());
        jobs.submitWithId("resume", input(), false, ignored -> callbacks.incrementAndGet());
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        jobs.close(1, 2000);
        Assert.assertTrue(worker().isTerminated());
        Assert.assertEquals("reconciling", jobs.get("resume").status());
        Assert.assertNotNull(repository.sharedRecord("job-inputs", "resume"));
        Assert.assertEquals(0, callbacks.get());
        verify(contents, never()).deleteOwner("jobs", "resume");
        when(repository.sharedRecords("jobs", true, 10))
                .thenAnswer(call -> List.of(repository.sharedRecord("jobs", "resume")));
        doReturn(LineageResponseConverter.writeResult(Map.of("changed", 1)))
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        try (var restarted = new LineageImportJobServiceImpl(store)) {
            restarted.recoverPending();
        }
        Assert.assertEquals("succeeded", jobs.get("resume").status());
        verify(store, times(2)).importFiles(anyList(), anyBoolean(), any());
        verify(contents).deleteOwner("jobs", "resume");
    }

    @Test
    public void testCloseReconcilesCommittedResultInsteadOfReportingFailure() throws Exception {
        var entered = new CountDownLatch(1);
        var committed = new java.util.concurrent.atomic.AtomicReference<DatabaseRevision>();
        when(repository.committedRevision("committed-stop")).thenAnswer(call -> committed.get());
        doAnswer(
                        call -> {
                            entered.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (InterruptedException expected) {
                                committed.set(new DatabaseRevision("source", 2, 2, 0, "committed"));
                                Thread.currentThread().interrupt();
                                throw new LineageStorageException("Commit response interrupted");
                            }
                            throw new AssertionError("Worker was not interrupted");
                        })
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        var callback = new java.util.concurrent.atomic.AtomicInteger();
        jobs.submitWithId("committed-stop", input(), false, ignored -> callback.incrementAndGet());
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        jobs.close(1, 2000);
        Assert.assertTrue(worker().isTerminated());
        Assert.assertEquals("succeeded", jobs.get("committed-stop").status());
        Assert.assertEquals(0, callback.get());
        verify(store).importFiles(anyList(), anyBoolean(), any());
    }

    @Test
    public void testClosePreservesShutdownThreadInterruptionAfterWorkerCleanup() throws Exception {
        var entered = interruptibleImport();
        jobs.submitWithId("interrupted-close", input(), false, ignored -> {});
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        try {
            Thread.currentThread().interrupt();
            jobs.close(5000, 2000);
            Assert.assertTrue(Thread.currentThread().isInterrupted());
            Assert.assertTrue(worker().isTerminated());
        } finally {
            Thread.interrupted();
        }
        Assert.assertEquals("reconciling", jobs.get("interrupted-close").status());
    }

    @Test
    public void testCloseReturnsAtDeadlineWhenWorkerDoesNotRespondToInterruption()
            throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(
                        call -> {
                            entered.countDown();
                            boolean done = false;
                            while (!done) {
                                try {
                                    done = release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException ignored) {
                                }
                            }
                            return LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        jobs.submitWithId("slow-stop", input(), false, ignored -> {});
        Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
        try {
            jobs.close(1, 1);
            Assert.assertFalse(worker().isTerminated());
            Assert.assertEquals("running", jobs.get("slow-stop").status());
            verify(contents, never()).deleteOwner("jobs", "slow-stop");
        } finally {
            release.countDown();
            Assert.assertTrue(worker().awaitTermination(5, TimeUnit.SECONDS));
        }
        Assert.assertEquals("succeeded", jobs.get("slow-stop").status());
    }

    private CountDownLatch interruptibleImport() {
        var entered = new CountDownLatch(1);
        doAnswer(
                        call -> {
                            entered.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (InterruptedException expected) {
                                Thread.currentThread().interrupt();
                                throw new CancellationException("shutdown");
                            }
                            throw new AssertionError("Worker was not interrupted");
                        })
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        return entered;
    }

    private ExecutorService worker() throws Exception {
        var field = LineageImportJobServiceImpl.class.getDeclaredField("executor");
        field.setAccessible(true);
        return (ExecutorService) field.get(jobs);
    }

    private void awaitClosing() throws Exception {
        var field = LineageImportJobServiceImpl.class.getDeclaredField("closed");
        field.setAccessible(true);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!field.getBoolean(jobs) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        Assert.assertTrue("Shutdown did not start", field.getBoolean(jobs));
    }

    public record HostBeans(
            DataSource source, LineageRepository repository, LineageServiceImpl store) {}

    @Configuration
    public static class ShutdownContext {
        @Bean(destroyMethod = "close")
        public DataSource primaryDataSource(HostBeans beans) {
            return beans.source();
        }

        @Bean
        @DependsOn("primaryDataSource")
        public LineageRepository lineageRepository(HostBeans beans) {
            return beans.repository();
        }

        @Bean
        @DependsOn("lineageRepository")
        public LineageServiceImpl lineageService(HostBeans beans) {
            return beans.store();
        }

        @Bean
        public LineageImportJobServiceImpl lineageJobs(LineageServiceImpl store) {
            return new LineageImportJobServiceImpl(store);
        }
    }

    @Test
    public void testWorkerReportsProgressPersistsSuccessAndPreservesInput() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
CountDownLatch release = new CountDownLatch(1);
CountDownLatch callback = new CountDownLatch(1);

        doAnswer(
                        call -> {
                            List<ImportFile> input = call.getArgument(0);
                            Assert.assertEquals("a.json", input.get(0).filename());
                            Assert.assertEquals("jobs/task/0", input.get(0).storageKey());
                            Consumer<ImportProgress> progress = call.getArgument(2);
                            progress.accept(
                                    new ImportProgress("validating", 1, 1, "a.json", "validated"));
                            entered.countDown();
                            Assert.assertTrue(release.await(5, TimeUnit.SECONDS));
                            return LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(store)
                .importFiles(anyList(), eq(true), any());
        try {
            Assert.assertEquals(
                    "task",
                    jobs.submitWithId(
                            "task",
                            input(),
                            true,
                            outcome -> {
                                Assert.assertEquals("succeeded", outcome);
                                callback.countDown();
                            }));
            Assert.assertTrue(entered.await(5, TimeUnit.SECONDS));
            Assert.assertEquals("running", jobs.get("task").status());
            Assert.assertEquals("a.json", jobs.get("task").filename());
            jobs.recoverPending();
            Assert.assertEquals(
                    "task",
                    jobs.submitWithId(
                            "task", input(), true, ignored -> Assert.fail("duplicate callback")));
        } finally {
            release.countDown();
        }
        Assert.assertTrue(callback.await(5, TimeUnit.SECONDS));
        awaitTerminal("task");
        Assert.assertEquals("succeeded", jobs.get("task").status());
        verify(store).beginOperation("task");
        verify(store).endOperation();
        verify(contents, timeout(1000)).deleteOwner("jobs", "task");
        jobs.close();
        Assert.assertThrows(IllegalStateException.class, () -> jobs.submit(input(), false));
        Assert.assertThrows(LineageImportJobNotFoundException.class, () -> jobs.get("unknown"));
    }

    @Test
    public void testValidationFailureRetainsFilenameAndAllowsNextJob() throws Exception {
        var issue =
                LineageIssue.of(
                        "INVALID_JSON", "invalid", "bad.json", "root", LineageIssue.Severity.ERROR);
        doThrow(new LineageDataValidationException(List.of(issue)))
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        String id = jobs.submit(input(), true);
        awaitTerminal(id);
        Assert.assertEquals("failed", jobs.get(id).status());
        Assert.assertEquals(List.of("bad.json"), jobs.get(id).failedFiles());
        doThrow(new IllegalArgumentException("fix input"))
                .when(store)
                .importFiles(anyList(), anyBoolean(), any());
        String next = jobs.submit(input(), false, ignored -> {});
        awaitTerminal(next);
        Assert.assertEquals("fix input", jobs.get(next).error());
    }

    @Test
    public void testReassignmentUsesValidatedScopeAndSelection() throws Exception {
        var selection = List.of(new LineageDocumentSelectionParam("document", "hash"));
        doAnswer(
                        call -> {
                            ((Consumer<ImportProgress>) call.getArgument(3))
                                    .accept(new ImportProgress("building", 1, 1, "", ""));
                            return LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(store)
                .reassign(eq(selection), eq(BusinessLine.YBT), eq("preview"), any());
        String legacy = jobs.submitReassignment(selection, BusinessLine.YBT, "preview");
        awaitTerminal(legacy);
        Assert.assertEquals("succeeded", jobs.get(legacy).status());
        verify(store).validateReassignment(selection, BusinessLine.YBT, "preview");
        var scope = new ImportScope("FSIS", "YBT", 1);
        when(store.reassignScoped(eq(selection), eq(scope), eq("scoped-preview"), any()))
                .thenAnswer(
                        call -> {
                            ((Consumer<ImportProgress>) call.getArgument(3))
                                    .accept(new ImportProgress("building", 1, 1, "", "scoped"));
                            return LineageResponseConverter.writeResult(Map.of("changed", 1));
                        });
        String scoped = jobs.submitScopedReassignment(selection, scope, "scoped-preview");
        awaitTerminal(scoped);
        Assert.assertEquals("succeeded", jobs.get(scoped).status());
        verify(store).validateScopedReassignment(selection, scope, "scoped-preview");
    }

    @Test
    public void testRecoveryUsesCommittedRevisionAndCleansExpiredHistory() {
        long now = System.currentTimeMillis();
        records.put(
                "jobs",
                "committed",
                Map.of(
                        "id",
                        "committed",
                        "status",
                        "reconciling",
                        "total",
                        1,
                        "dry_run",
                        false,
                        "worker_token",
                        "",
                        "started_at",
                        now,
                        "updated_at",
                        now));
        DatabaseRevision revision = new DatabaseRevision("source", 2, 1, 1, "published");
        when(repository.committedRevision("committed")).thenReturn(revision);
        Assert.assertEquals("succeeded", jobs.get("committed").status());
        var expired = repository.sharedRecord("jobs", "committed");
        records.put("job-inputs", "committed", Map.of("files", List.of()));
        when(repository.expiredSharedRecords("jobs", 20)).thenReturn(List.of(expired));
        jobs.recoverPending();
        verify(repository).deleteSharedRecord(expired);
        verify(contents).deleteOwner("jobs", "committed");
    }

    @Test
    public void testPreparationFailureIsTerminalAndDoesNotExecuteImport() {
        doThrow(new IllegalStateException("staging unavailable"))
                .when(contents)
                .save(anyString(), anyString(), anyString(), any());
        Assert.assertThrows(
                IllegalStateException.class,
                () -> jobs.submitWithId("failed", input(), false, ignored -> {}));
        Assert.assertEquals("failed", jobs.get("failed").status());
        verify(store, never()).importFiles(anyList(), anyBoolean(), any());
        verify(contents).deleteOwner("jobs", "failed");
    }

    private List<ImportFile> input() {
        return List.of(new ImportFile(BusinessLine.EAST, "a.json", "{}"));
    }

    private void awaitTerminal(String id) throws Exception {
        for (int i = 0; i < 500; i++) {
            if (List.of("succeeded", "failed")
                    .contains(repository.sharedRecord("jobs", id).data().get("status"))) {
                // wait for cleanup as well, so a following submission cannot race the prior worker.
                verify(contents, timeout(1000).atLeastOnce()).deleteOwner("jobs", id);
                return;
            }
            Thread.sleep(10);
        }
        Assert.fail("job did not finish: " + id);
    }
}
