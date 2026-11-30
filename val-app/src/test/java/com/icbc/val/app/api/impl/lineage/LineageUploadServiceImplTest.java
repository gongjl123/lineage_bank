package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import org.junit.Assert;
import com.icbc.val.api.lineage.*;
import com.icbc.val.api.lineage.dto.*;
import com.icbc.val.api.lineage.param.*;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.*;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageUploadServiceImplTest {
    @Mock private LineageRepository repository;
    @Mock private LineageFileRepository contents;
    @Mock private LineageImportJobService jobs;
    private SharedRecordFixture records;
    private LineageUploadServiceImpl uploads;

    @Before
    public void setUp() {
        records = new SharedRecordFixture(repository);
        when(repository.fileContents()).thenReturn(contents);
        uploads = new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs);
    }

    @After
    public void tearDown() {
        uploads.close();
    }

    @Test
    public void testUploadRestoresSessionAndSubmitsExactFileReference() throws Exception {
        var scope = new ImportScope("FSIS", "YBT", 1);
        var session =
                uploads.createScoped(
                        List.of(
                                new LineageUploadFileParam("分片/a.json", 2, 0),
                                new LineageUploadFileParam(".ipynb_checkpoints/a.json", 2, 0)),
                        scope);
        String id = session.id();
        Assert.assertEquals(1, session.ignored().intValue());
        Assert.assertEquals(1048576L, uploads.limits().maxFileBytes().longValue());
        uploads.create(List.of(new LineageUploadFileParam("empty.json", 0, 0)), BusinessLine.EAST);
        var receipt = uploads.upload(id, 0, new ByteArrayInputStream(new byte[] {'{', '}'}), 2);
        Assert.assertTrue(receipt.uploaded());
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(contents)
                .save(eq("uploads"), eq(id), startsWith("uploads/" + id + "/0-"), bytes.capture());
        Assert.assertArrayEquals(new byte[] {'{', '}'}, bytes.getValue());
        uploads.close(); // 下一次从持久化状态恢复。
        Assert.assertEquals(1, uploads.get(id).uploaded().intValue());
        when(jobs.submitWithId(anyString(), anyList(), eq(true), any()))
                .thenAnswer(call -> call.getArgument(0));
        when(jobs.get(anyString()))
                .thenReturn(LineageResponseConverter.jobStatus(Map.of("status", "running")));
        var submitted =
                uploads.submit(
                        id,
                        true,
                        jobs,
                        List.of(
                                new LineageImportDecisionParam(
                                        "分片/a.json", "add", null, null, null)));
        Assert.assertEquals("processing", uploads.get(id).status());
        ArgumentCaptor<List> files = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Consumer> callback = ArgumentCaptor.forClass(Consumer.class);
        verify(jobs)
                .submitWithId(eq(submitted.id()), files.capture(), eq(true), callback.capture());
        ImportFile file = (ImportFile) files.getValue().get(0);
        Assert.assertEquals(scope, file.scope());
        Assert.assertEquals("add", file.decision().action());
        Assert.assertEquals(receipt.sha256(), file.expectedSha256());
        Assert.assertTrue(uploads.submit(id, true, jobs).existing());
        records.put("jobs", submitted.id(), Map.of("status", "succeeded", "dry_run", true));
        callback.getValue().accept("succeeded");
        uploads.close();
        Assert.assertEquals("validated", uploads.get(id).status());
        Assert.assertEquals("cancelled", uploads.cancel(id).status());
        verify(contents).deleteOwner("uploads", id);
    }

    @Test
    public void testUploadBatchPersistsOnlyBatchBoundaries() {
        byte[] content = new byte[] {'{', '}'};
        String id =
                uploads
                        .create(
                                List.of(
                                        new LineageUploadFileParam("first.json", 2, 0),
                                        new LineageUploadFileParam("second.json", 2, 0)),
                                BusinessLine.EAST)
                        .id();

        uploads.uploadBatch(
                id,
                List.of(
                        new LineageUploadPart(
                                0, () -> new ByteArrayInputStream(content), content.length),
                        new LineageUploadPart(
                                1, () -> new ByteArrayInputStream(content), content.length)));

        Assert.assertEquals(2, uploads.get(id).uploaded().intValue());
        verify(contents, times(2)).save(eq("uploads"), eq(id), anyString(), any());
        verify(repository, times(2))
                .updateSharedRecord(any(), anyMap(), anyBoolean(), anyLong(), anyLong());
    }

    @Test
    public void testUploadBatchKeepsCompletedFilesAfterLaterFailure() {
        byte[] content = new byte[] {'{', '}'};
        String id =
                uploads
                        .create(
                                List.of(
                                        new LineageUploadFileParam("first.json", 2, 0),
                                        new LineageUploadFileParam("second.json", 2, 0)),
                                BusinessLine.EAST)
                        .id();

        Assert.assertThrows(
                LineageUploadException.class,
                () ->
                        uploads.uploadBatch(
                                id,
                                List.of(
                                        new LineageUploadPart(
                                                0,
                                                () -> new ByteArrayInputStream(content),
                                                content.length),
                                        new LineageUploadPart(
                                                1,
                                                () -> new ByteArrayInputStream(new byte[] {'{'}),
                                                1))));

        Assert.assertEquals(1, uploads.get(id).uploaded().intValue());
        verify(contents, never()).delete(startsWith("uploads/" + id + "/0-"));
        uploads.uploadBatch(
                id,
                List.of(
                        new LineageUploadPart(
                                1, () -> new ByteArrayInputStream(content), content.length)));
        Assert.assertEquals(2, uploads.get(id).uploaded().intValue());
    }

    @Test
    public void testLostBatchReplyKeepsCommittedContentAfterReload() {
        String id = uploads.create(List.of(new LineageUploadFileParam("a.json", 2, 0)), BusinessLine.EAST).id();
        doAnswer(call -> {
            Map<String, Object> data = call.getArgument(1);
            var saved = records.put("uploads", id, data);
            if (data.get("inflight") == null) {
                throw new IllegalStateException("lost confirmation");
            }
            return saved;
        }).when(repository).updateSharedRecord(any(), anyMap(), anyBoolean(), anyLong(), anyLong());

        var part = new LineageUploadPart(0, () -> new ByteArrayInputStream(new byte[2]), 2);
        Assert.assertThrows(LineageUploadException.class, () -> uploads.uploadBatch(id, List.of(part)));
        uploads.close();
        Assert.assertEquals(1, uploads.get(id).uploaded().intValue());
        verify(contents, never()).delete(anyString());
    }

    @Test
    public void testCommitReconcilesCompletedTaskAndRemovesStagedContent() {
        String id = uploadedEmpty();
        when(jobs.submitWithId(anyString(), anyList(), eq(false), any()))
                .thenAnswer(call -> call.getArgument(0));
        String task = uploads.submit(id, false, jobs).id();
        records.put("jobs", task, Map.of("status", "succeeded", "dry_run", false));
        when(jobs.get(task))
                .thenReturn(
                        LineageResponseConverter.jobStatus(
                                Map.of("id", task, "status", "succeeded")));
        Assert.assertEquals("succeeded", uploads.get(id).status());
        Assert.assertTrue(uploads.submit(id, false, jobs).existing());
        verify(contents).deleteOwner("uploads", id);
    }

    @Test
    public void testIncompleteUploadCanRetryAndInvalidChoicesDoNotSubmit() {
        String id =
                uploads.create(
                                List.of(new LineageUploadFileParam("a.json", 2, 0)),
                                BusinessLine.EAST)
                        .id();
        Assert.assertThrows(LineageUploadException.class, () -> uploads.submit(id, true, jobs));
        Assert.assertThrows(
                LineageUploadException.class,
                () -> uploads.upload(id, 0, new ByteArrayInputStream(new byte[] {1}), 2));
        Assert.assertEquals(0, uploads.get(id).uploaded().intValue());
        verify(contents).delete(startsWith("uploads/" + id));
        Assert.assertThrows(
                LineageUploadException.class,
                () -> uploads.upload(id, 0, new ByteArrayInputStream(new byte[3]), 2));
        uploads.upload(id, 0, new ByteArrayInputStream(new byte[2]), 2);
        Assert.assertThrows(
                LineageUploadException.class,
                () -> uploads.upload(id, 0, new ByteArrayInputStream(new byte[2]), 2));
        Assert.assertThrows(
                LineageUploadException.class,
                () ->
                        uploads.submit(
                                id,
                                true,
                                jobs,
                                List.of(
                                        new LineageImportDecisionParam(
                                                "unknown.json", "add", null, null, null))));
        verifyZeroInteractions(jobs);
    }

    @Test
    public void testInvalidDeclarationAndDatabaseQuotaAreReported() {
        for (String name : List.of("../a.json", "/a.json", "a.txt", "a//b.json")) {
            Assert.assertThrows(
                    LineageUploadException.class,
                    () ->
                            uploads.create(
                                    List.of(new LineageUploadFileParam(name, 0, 0)),
                                    BusinessLine.EAST));
        }
        Assert.assertThrows(
                LineageUploadException.class, () -> uploads.create(List.of(), BusinessLine.EAST));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageUploadServiceImpl(0, 2, 3, 3600, repository, jobs));
        Assert.assertThrows(LineageUploadException.class, () -> uploads.get("missing"));
        doThrow(new IllegalStateException("quota"))
                .when(repository)
                .createSharedRecord(
                        anyString(),
                        anyString(),
                        anyMap(),
                        anyBoolean(),
                        anyLong(),
                        any(LineageSharedRecordLimitsDO.class));
        Assert.assertEquals(
                409,
                Assert.assertThrows(
                                LineageUploadException.class,
                                () ->
                                        uploads.create(
                                                List.of(new LineageUploadFileParam("a.json", 0, 0)),
                                                BusinessLine.EAST))
                        .status());
    }

    @Test
    public void testCleanupExpiresIdleSessionAndRetriesPendingRemoval() {
        String id = uploadedEmpty();
        var existing = repository.sharedRecord("uploads", id);
        var expired =
                new LineageSharedRecordDO(
                        "uploads", id, existing.version() + 1, existing.data(), 1, 2, 3);
        records.records.put("uploads/" + id, expired);
        when(repository.sharedRecords("uploads", true, 100)).thenReturn(List.of(expired));
        when(repository.expiredSharedRecords("uploads", 20)).thenReturn(List.of(expired));
        uploads.scheduledCleanup();
        verify(repository).deleteSharedRecord(expired);
        verify(contents, atLeastOnce()).deleteOwner("uploads", id);
        Assert.assertThrows(LineageUploadException.class, () -> uploads.get(id));
    }

    private String uploadedEmpty() {
        String id =
                uploads.create(
                                List.of(new LineageUploadFileParam("empty.json", 0, 0)),
                                BusinessLine.EAST)
                        .id();
        uploads.upload(id, 0, new ByteArrayInputStream(new byte[0]), 0);
        return id;
    }
}
