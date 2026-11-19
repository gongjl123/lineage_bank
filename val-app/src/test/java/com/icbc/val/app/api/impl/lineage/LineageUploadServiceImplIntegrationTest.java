package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.api.lineage.param.LineageUploadFileParam;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;

import static com.icbc.val.app.api.impl.lineage.ImportServiceFixture.*;

public class LineageUploadServiceImplIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testMissingStagedFileFailsInWorkerWithFilenameAndNoWrites() throws Exception {
        Path root = temporary.newFolder("missing-staged").toPath();
        try (LineageServiceImpl store = store(temporary.newFile("missing.sqlite3").toPath());
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs)) {
            byte[] raw = document("missing").getBytes(StandardCharsets.UTF_8);
            String session =
                    String.valueOf(
                            wire(uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "missing.json", raw.length, 0)),
                                            BusinessLine.STANDARD))
                                    .get("id"));
            wire(uploads.upload(session, 0, new ByteArrayInputStream(raw), raw.length));
            store.repository().fileContents().deleteOwner("uploads", session);
            String id = String.valueOf(wire(uploads.submit(session, false, jobs)).get("id"));
            await(jobs, id);
            assertEquals("failed", wire(jobs.get(id)).get("status"));
            assertEquals("missing.json", wire(jobs.get(id)).get("filename"));
            assertEquals(List.of("missing.json"), wire(jobs.get(id)).get("failedFiles"));
            assertEquals("failed", wire(uploads.get(session)).get("status"));
            assertTrue(store.snapshot().documents().isEmpty());
        }
    }

    @Test
    public void testClosingUploadsDoesNotDeleteFilesStillNeededByWorker() throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        CountDownLatch entered = new CountDownLatch(1);
CountDownLatch release = new CountDownLatch(1);

        doAnswer(
                        invocation -> {
                            List<ImportFile> files = invocation.getArgument(0);
                            entered.countDown();
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                            assertEquals(document("shutdown"), files.get(0).readContent());
                            return com.icbc.val.app.api.impl.lineage.converter
                                    .LineageResponseConverter.writeResult(Map.of("changed", 1));
                        })
                .when(mocked)
                .importFiles(any(), anyBoolean(), any());
        try (LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked);
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, mocked.repository(), jobs)) {
            byte[] raw = document("shutdown").getBytes(StandardCharsets.UTF_8);
            String session =
                    String.valueOf(
                            wire(uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "shutdown.json", raw.length, 0)),
                                            BusinessLine.STANDARD))
                                    .get("id"));
            wire(uploads.upload(session, 0, new ByteArrayInputStream(raw), raw.length));
            String id = String.valueOf(wire(uploads.submit(session, false, jobs)).get("id"));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(id, wire(uploads.submit(session, false, jobs)).get("id"));
                uploads.close();
            } finally {
                release.countDown();
            }
            await(jobs, id);
            assertEquals("succeeded", wire(jobs.get(id)).get("status"));
        }
    }

    @Test
    public void testDiskBackedUploadCanValidateThenCommitWithoutDuplicateHistory()
            throws Exception {
        Path root = temporary.newFolder("uploads").toPath();
        LineageServiceImpl store = store(temporary.newFile("uploads.sqlite3").toPath());
        LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
        LineageUploadServiceImpl uploads =
                new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs);
        byte[] raw = document("upload").getBytes(StandardCharsets.UTF_8);
        List<LineageUploadFileParam> manifest =
                List.of(
                        new LineageUploadFileParam("folder/upload.json", raw.length, 1),
                        new LineageUploadFileParam(
                                "folder/.ipynb_checkpoints/ignored.json", 10, 0));
        Map<String, Object> created = wire(uploads.create(manifest, BusinessLine.STANDARD));
        String session = String.valueOf(created.get("id"));
        assertEquals(1, created.get("total"));
        assertEquals(1, created.get("ignored"));
        assertFalse(wire(uploads.limits()).isEmpty());
        assertThrows(
                LineageUploadException.class,
                () ->
                        wire(
                                uploads.upload(
                                        session,
                                        0,
                                        new ByteArrayInputStream(raw),
                                        raw.length - 1)));
        assertThrows(
                LineageUploadException.class,
                () ->
                        wire(
                                uploads.upload(
                                        session,
                                        0,
                                        new ByteArrayInputStream(
                                                java.util.Arrays.copyOf(raw, raw.length - 1)),
                                        -1)));
        Map<String, Object> uploaded =
                wire(uploads.upload(session, 0, new ByteArrayInputStream(raw), raw.length));
        assertTrue((Boolean) uploaded.get("uploaded"));
        assertThrows(
                LineageUploadException.class,
                () -> wire(uploads.upload(session, 0, new ByteArrayInputStream(raw), raw.length)));

        String previewJob = String.valueOf(wire(uploads.submit(session, true, jobs)).get("id"));
        await(jobs, previewJob);
        assertEquals("validated", wire(uploads.get(session)).get("status"));
        assertEquals(0, store.snapshot().documents().size());
        String commitJob = String.valueOf(wire(uploads.submit(session, false, jobs)).get("id"));
        await(jobs, commitJob);
        assertEquals(1, store.snapshot().documents().size());
        assertEquals("succeeded", wire(uploads.get(session)).get("status"));
        assertEquals(commitJob, wire(uploads.submit(session, false, jobs)).get("id"));

        String storedId = "standard:upload";
        String hash = store.snapshot().documents().get(storedId).hash();
        List<LineageDocumentSelectionParam> selection =
                List.of(new LineageDocumentSelectionParam(storedId, hash));
        Map<String, Object> preview = wire(store.previewReassignment(selection, BusinessLine.YBT));
        String reassignment =
                jobs.submitReassignment(
                        selection, BusinessLine.YBT, String.valueOf(preview.get("previewToken")));
        await(jobs, reassignment);
        assertEquals("reassign", wire(jobs.get(reassignment)).get("operation"));
        assertTrue(store.snapshot().documents().containsKey("ybt:upload"));

        Map<String, Object> other =
                wire(
                        uploads.create(
                                List.of(new LineageUploadFileParam("cancel.json", raw.length, 0)),
                                BusinessLine.EAST));
        assertEquals(
                "cancelled", wire(uploads.cancel(String.valueOf(other.get("id")))).get("status"));
        assertThrows(LineageUploadException.class, () -> wire(uploads.get("missing")));
        uploads.close();
        jobs.close();
        store.close();
    }

    @Test
    public void testEmptyUploadsAreAcceptedAndSkippedThroughPreviewAndDurableImport()
            throws Exception {
        Path root = temporary.newFolder("empty-uploads").toPath();
        try (LineageServiceImpl store = store(temporary.newFile("empty-uploads.sqlite3").toPath());
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs)) {
            List<String> names = List.of("zero.json", "spaces.json", "bom.json", "valid.json");
            List<byte[]> contents =
                    List.of(
                            new byte[0],
                            " \t\r\n".getBytes(StandardCharsets.UTF_8),
                            "\uFEFF \r\n".getBytes(StandardCharsets.UTF_8),
                            document("valid").getBytes(StandardCharsets.UTF_8));
            var manifest = new java.util.ArrayList<LineageUploadFileParam>();
            for (int i = 0; i < names.size(); i++) {
                manifest.add(new LineageUploadFileParam(names.get(i), contents.get(i).length, 0));
            }
            String session = uploads.create(manifest, BusinessLine.YBT).id();
            for (int i = 0; i < names.size(); i++) {
                uploads.upload(
                        session,
                        i,
                        new ByteArrayInputStream(contents.get(i)),
                        contents.get(i).length);
            }
            assertEquals(Long.valueOf(4), uploads.get(session).uploaded());
            for (boolean dry : List.of(true, false)) {
                String id = uploads.submit(session, dry, jobs).id();
                await(jobs, id);
                var status = jobs.get(id);
                assertEquals(String.valueOf(wire(status)), "succeeded", status.status());
                assertEquals(Long.valueOf(3), status.result().skippedEmpty());
                assertEquals(names.subList(0, 3), status.result().skippedEmptyFiles());
                assertEquals(Long.valueOf(1), status.result().added());
                assertEquals(dry ? 0 : 1, store.snapshot().documents().size());
            }
            var before = store.snapshot().revision();
            String emptySession =
                    uploads.create(
                                    List.of(new LineageUploadFileParam("valid.json", 0, 0)),
                                    BusinessLine.YBT)
                            .id();
            uploads.upload(emptySession, 0, new ByteArrayInputStream(new byte[0]), 0);
            for (boolean dry : List.of(true, false)) {
                String id = uploads.submit(emptySession, dry, jobs).id();
                await(jobs, id);
                var status = jobs.get(id);
                assertEquals(String.valueOf(wire(status)), "succeeded", status.status());
                assertEquals(Long.valueOf(1), status.result().skippedEmpty());
                assertEquals(Long.valueOf(0), status.result().changed());
                assertFalse(status.result().graphRebuilt());
                assertEquals(before, store.snapshot().revision());
                assertEquals(1, store.snapshot().documents().size());
            }
        }
    }

    @Test
    public void testUploadManifestRejectsUnsafeOrInvalidInputs() throws Exception {
        Path root = temporary.newFolder("invalid-uploads").toPath();
        try (LineageServiceImpl store = store(temporary.newFile("invalid.sqlite3").toPath());
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store)) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new LineageUploadServiceImpl(0, 1, 1, 1, store.repository(), jobs));
            LineageUploadServiceImpl uploads =
                    new LineageUploadServiceImpl(1, 1, 1, 3600, store.repository(), jobs);
            assertThrows(
                    LineageUploadException.class,
                    () -> wire(uploads.create(List.of(), BusinessLine.EAST)));
            assertThrows(
                    LineageUploadException.class,
                    () ->
                            wire(
                                    uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "../bad.json", 1, 0)),
                                            BusinessLine.EAST)));
            assertThrows(
                    LineageUploadException.class,
                    () ->
                            wire(
                                    uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "large.json", 2 * 1024 * 1024L, 0)),
                                            BusinessLine.EAST)));
            assertThrows(
                    LineageUploadException.class,
                    () ->
                            wire(
                                    uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "negative.json", -1, 0)),
                                            BusinessLine.EAST)));
            assertThrows(
                    LineageUploadException.class,
                    () ->
                            wire(
                                    uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam("same.json", 1, 0),
                                                    new LineageUploadFileParam("same.json", 1, 0)),
                                            BusinessLine.EAST)));
            wire(
                    uploads.create(
                            List.of(new LineageUploadFileParam("first.json", 1, 0)),
                            BusinessLine.EAST));
            wire(
                    uploads.create(
                            List.of(new LineageUploadFileParam("second.json", 1, 0)),
                            BusinessLine.STD));
            assertEquals(422, new LineageUploadException("invalid").status());
            uploads.close();

            LineageUploadServiceImpl expiring =
                    new LineageUploadServiceImpl(1, 1, 1, 1, store.repository(), jobs);
            String id =
                    String.valueOf(
                            wire(expiring.create(
                                            List.of(new LineageUploadFileParam("old.json", 1, 0)),
                                            BusinessLine.EAST))
                                    .get("id"));
            Thread.sleep(1100);
            assertThrows(LineageUploadException.class, () -> wire(expiring.get(id)));
            expiring.close();
        }
    }

    @Test
    public void testCancelReconcilesFinishedUploadButStillRejectsAnActiveJob() throws Exception {
        LineageServiceImpl mocked = mockStore(temporary.newFile().toPath());
        CountDownLatch entered = new CountDownLatch(1);
CountDownLatch release = new CountDownLatch(1);

        doAnswer(
                        invocation -> {
                            entered.countDown();
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                            throw new IllegalArgumentException("invalid JSON");
                        })
                .when(mocked)
                .importFiles(any(), anyBoolean(), any());
        Path root = temporary.newFolder("cancel-reconciliation").toPath();
        try (LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(mocked);
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, mocked.repository(), jobs)) {
            byte[] raw = document("cancel-reconciliation").getBytes(StandardCharsets.UTF_8);
            String session =
                    String.valueOf(
                            wire(uploads.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "sample.json", raw.length, 0)),
                                            BusinessLine.EAST))
                                    .get("id"));
            wire(uploads.upload(session, 0, new ByteArrayInputStream(raw), raw.length));
            String id = String.valueOf(wire(uploads.submit(session, true, jobs)).get("id"));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertThrows(LineageUploadException.class, () -> wire(uploads.cancel(session)));
            } finally {
                release.countDown();
            }
            await(jobs, id);
            assertEquals("failed", wire(jobs.get(id)).get("status"));
            assertEquals(
                    "processing",
                    mocked.repository().sharedRecord("uploads", session).data().get("status"));
            assertEquals("cancelled", wire(uploads.cancel(session)).get("status"));
            assertTrue(mocked.repository().sharedRecords("uploads", true, 10).isEmpty());
        } finally {
            release.countDown();
            mocked.repository().close();
        }
    }
}
