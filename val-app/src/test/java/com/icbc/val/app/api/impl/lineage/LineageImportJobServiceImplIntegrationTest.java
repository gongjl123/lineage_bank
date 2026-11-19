package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.api.lineage.LineageImportJobNotFoundException;

import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageIssue;

import com.icbc.val.common.exception.LineageDataValidationException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import static com.icbc.val.app.api.impl.lineage.ImportServiceFixture.*;

public class LineageImportJobServiceImplIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testTrimsCompletedTaskHistoryAndItsInputsWhenAnotherTaskIsSubmitted()
            throws Exception {
        LineageServiceImpl store = mockStore(temporary.newFile().toPath());
        var repository = store.repository();
        repository.createSharedRecord(
                "jobs",
                "oldest",
                Map.of("status", "succeeded"),
                false,
                0,
                new LineageSharedRecordLimitsDO(86400000, 0, 0));
        repository.createSharedRecord(
                "job-inputs",
                "oldest",
                Map.of("files", List.of()),
                false,
                0,
                new LineageSharedRecordLimitsDO(86400000, 0, 0));
        for (int index = 0; index < 20; index++) {
            repository.createSharedRecord(
                    "jobs",
                    "finished-" + index,
                    Map.of("status", "failed"),
                    false,
                    0,
                    new LineageSharedRecordLimitsDO(86400000, 0, 0));
        }
        doAnswer(
                        invocation ->
                                com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter
                                        .writeResult(Map.of("changed", 0)))
                .when(store)
                .importFiles(any(), anyBoolean(), any());
        try (var jobs = new LineageImportJobServiceImpl(store)) {
            String id =
                    jobs.submit(
                            List.of(
                                    new ImportFile(
                                            BusinessLine.EAST,
                                            "current.json",
                                            document("current"))),
                            true);
            await(jobs, id);
            assertEquals("succeeded", jobs.get(id).status());
            assertEquals(20, repository.sharedRecords("jobs", false, 100).size());
            assertNull(repository.sharedRecord("jobs", "oldest"));
            assertNull(repository.sharedRecord("job-inputs", "oldest"));
        }
    }

    @Test
    public void testAsyncResultsHideInternalFailuresAndKeepActionableBusinessMessages()
            throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        RuntimeException[] failures = {
            new LineageStorageException("internal-database-details"),
            new NullPointerException("internal-runtime-details"),
            new LineageBizException(LineageErrorCode.INTERNAL_ERROR, "internal-upload-details"),
            new LineageBizException(LineageErrorCode.INVALID_DATA, "fix input"),
            new IllegalArgumentException("fix input"),
            new IllegalStateException("retry operation"),
            new IllegalArgumentException(),
            new IllegalArgumentException(" ")
        };
        List<ImportFile> files =
                List.of(new ImportFile(BusinessLine.EAST, "a.json", document("a")));
        try (LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked)) {
            for (RuntimeException failure : failures) {
                doThrow(failure).when(mocked).importFiles(any(), anyBoolean(), any());
                String id = jobs.submit(files, false);
                await(jobs, id);
                assertEquals("failed", wire(jobs.get(id)).get("status"));
                String message = String.valueOf(wire(jobs.get(id)).get("error"));
                assertFalse(message.contains("internal-"));
                if ("fix input".equals(failure.getMessage())) {
                    assertEquals("fix input", message);
                }
                if ("retry operation".equals(failure.getMessage())) {
                    assertEquals("retry operation", message);
                }
            }
        }
    }

    @Test
    public void testFatalWorkerFailureBecomesTerminalAndAllowsRetry() throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        doThrow(new AssertionError("simulated worker error"))
                .when(mocked)
                .importFiles(any(), anyBoolean(), any());
        List<ImportFile> files =
                List.of(new ImportFile(BusinessLine.EAST, "a.json", document("a")));
        try (LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked)) {
            java.util.concurrent.atomic.AtomicReference<String> finished =
                    new java.util.concurrent.atomic.AtomicReference<>();
            String id = jobs.submit(files, false, finished::set);
            await(jobs, id);
            assertEquals("failed", wire(jobs.get(id)).get("status"));
            assertEquals("failed", finished.get());
            assertTrue(String.valueOf(wire(jobs.get(id)).get("error")).contains("AssertionError"));
            doAnswer(
                            invocation ->
                                    com.icbc.val.app.api.impl.lineage.converter
                                            .LineageResponseConverter.writeResult(
                                            Map.of("changed", 1)))
                    .when(mocked)
                    .importFiles(any(), anyBoolean(), any());
            String retried =
                    jobs.submit(
                            files,
                            false,
                            status -> {
                                throw new IllegalStateException("cleanup failed");
                            });
            await(jobs, retried);
            assertEquals("succeeded", wire(jobs.get(retried)).get("status"));
        }
    }

    @Test
    public void testTerminalResultWaitsForSessionCallbackAndClosedWorkerRejectsNewJobs()
            throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        doAnswer(
                        invocation ->
                                com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter
                                        .writeResult(Map.of("changed", 1)))
                .when(mocked)
                .importFiles(any(), anyBoolean(), any());
        LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked);
        CountDownLatch finishing = new CountDownLatch(1);
CountDownLatch release = new CountDownLatch(1);

        List<ImportFile> files =
                List.of(new ImportFile(BusinessLine.EAST, "a.json", document("a")));
        try {
            String id =
                    jobs.submit(
                            files,
                            false,
                            status -> {
                                finishing.countDown();
                                try {
                                    assertTrue(release.await(5, TimeUnit.SECONDS));
                                } catch (InterruptedException exception) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(exception);
                                }
                            });
            assertTrue(finishing.await(5, TimeUnit.SECONDS));
            assertEquals("running", wire(jobs.get(id)).get("status"));
            assertTrue(((Number) wire(jobs.get(id)).get("idleMillis")).longValue() >= 0);
            assertThrows(IllegalStateException.class, () -> jobs.submit(files, false));
            release.countDown();
            await(jobs, id);
            assertEquals("succeeded", wire(jobs.get(id)).get("status"));
        } finally {
            release.countDown();
            jobs.close();
        }
        assertThrows(IllegalStateException.class, () -> jobs.submit(files, false));
    }

    @Test
    public void testBackgroundJobsExposeProgressFailureAndSingleWorkerLimit() throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(
                        invocation -> {
                            Consumer<ImportProgress> progress = invocation.getArgument(2);
                            progress.accept(
                                    new ImportProgress("validating", 1, 2, "b.json", "正在校验文件"));
                            entered.countDown();
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                            progress.accept(
                                    new ImportProgress("building", 0, 0, "", "正在分析 SQL 和字段关系"));
                            building.countDown();
                            assertTrue(finish.await(5, TimeUnit.SECONDS));
                            return com.icbc.val.app.api.impl.lineage.converter
                                    .LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(mocked)
                .importFiles(any(), anyBoolean(), any());
        LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked);
        List<ImportFile> files =
                List.of(
                        new ImportFile(BusinessLine.EAST, "a.json", document("a")),
                        new ImportFile(BusinessLine.EAST, "b.json", document("b")));
        String id = jobs.submit(files, false);
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertEquals("running", wire(jobs.get(id)).get("status"));
        Map<String, Object> validating = wire(jobs.get(id));
        assertEquals(1L, ((Number) validating.get("phaseProcessed")).longValue());
        assertEquals(2L, ((Number) validating.get("phaseTotal")).longValue());
        assertEquals("b.json", validating.get("filename"));
        assertThrows(IllegalStateException.class, () -> jobs.submit(files, false));
        assertThrows(LineageImportJobNotFoundException.class, () -> wire(jobs.get("missing")));
        release.countDown();
        assertTrue(building.await(5, TimeUnit.SECONDS));
        assertEquals("building", wire(jobs.get(id)).get("phase"));
        assertEquals(0L, ((Number) wire(jobs.get(id)).get("phaseTotal")).longValue());
        assertEquals("正在分析 SQL 和字段关系", wire(jobs.get(id)).get("message"));
        assertEquals("running", wire(jobs.get(id)).get("status"));
        assertEquals("validating", validating.get("phase"));
        assertTrue(((Number) wire(jobs.get(id)).get("elapsedMillis")).longValue() >= 0);
        finish.countDown();
        await(jobs, id);
        assertEquals("succeeded", wire(jobs.get(id)).get("status"));
        jobs.close();

        LineageServiceImpl failing = mockStore(temporary.newFile().toPath());
        LineageIssue issue =
                LineageIssue.of(
                        "INVALID_JSON", "bad", "bad.json", "root", LineageIssue.Severity.ERROR);
        doThrow(new LineageDataValidationException(List.of(issue)))
                .when(failing)
                .importFiles(any(), anyBoolean(), any());
        LineageImportJobServiceImpl failedJobs = new LineageImportJobServiceImpl(failing);
        String failedId = failedJobs.submit(files, true);
        await(failedJobs, failedId);
        assertEquals("failed", wire(failedJobs.get(failedId)).get("status"));
        assertEquals(List.of("bad.json"), wire(failedJobs.get(failedId)).get("failedFiles"));
        failedJobs.close();
    }
}
