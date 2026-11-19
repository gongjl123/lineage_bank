package com.icbc.val.app.api.impl.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.api.lineage.param.LineageImportDecisionParam;
import com.icbc.val.api.lineage.param.LineageUploadFileParam;
import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.util.*;
import static org.junit.Assert.*;

public class ImportConflictIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testReviewBlocksOverwriteAndExplicitAddAndUpdatePreserveTheOtherSource()
            throws Exception {
        Path db = temporary.newFile().toPath();
        ImportFile old = file("old/job.json", "S.A::C", "S.OUT::C", null);
        ImportFile next = file("new/JOB.JSON", "S.B::C", "S.OUT::C", null);
        try (LineageServiceImpl store = store(db)) {
            assertEquals(Long.valueOf(1), store.importFiles(List.of(old), false).added());
            var snapshot = store.snapshot();
            var preview = store.importFiles(List.of(next), true);
            var issue = preview.issues().get(0);
            assertEquals("IMPORT_NAME_CONFLICT", issue.code());
            assertEquals(1, issue.data().path("files").size());
            assertEquals(
                    1,
                    issue.data()
                            .path("files")
                            .get(0)
                            .path("candidates")
                            .get(0)
                            .path("modified_targets")
                            .asInt());
            assertSame(snapshot, store.snapshot());
            assertThrows(
                    LineageDataValidationException.class,
                    () ->
                            store.importFiles(
                                    List.of(
                                            file("unrelated.json", "S.X::C", "S.OTHER::C", null),
                                            next),
                                    false));
            assertSame(snapshot, store.snapshot());
            assertEquals(
                    Long.valueOf(1),
                    store.importFiles(List.of(choice(next, "skip", null)), false).unchanged());
            assertSame(snapshot, store.snapshot());
            assertEquals(
                    Long.valueOf(1),
                    store.importFiles(List.of(choice(next, "add", null)), false).added());
            assertEquals(2, store.snapshot().documents().size());
            assertTrue(store.snapshot().raw().valueEdge("column:S.A::C", "column:S.OUT::C"));
            assertTrue(store.snapshot().raw().valueEdge("column:S.B::C", "column:S.OUT::C"));
            var original = store.snapshot().documents().get("east:legacy:old/job.json");
            ImportFile replacement = file("third/job.json", "S.C::C", "S.OUT::C", null);
            assertEquals(
                    Long.valueOf(1),
                    store.importFiles(List.of(choice(replacement, "update", original)), false)
                            .updated());
            assertEquals(2, store.snapshot().documents().size());
            assertTrue(store.snapshot().raw().valueEdge("column:S.C::C", "column:S.OUT::C"));
            assertTrue(store.snapshot().raw().valueEdge("column:S.B::C", "column:S.OUT::C"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.snapshot().raw().node("column:S.A::C"));
            assertThrows(
                    LineageDataValidationException.class,
                    () ->
                            store.importFiles(
                                    List.of(choice(replacement, "update", original)), false));
            assertEquals(Long.valueOf(1), store.importFiles(List.of(next), false).unchanged());
        }
        try (LineageServiceImpl store = store(db)) {
            assertEquals(2, store.snapshot().documents().size());
            assertEquals(Long.valueOf(1), store.importFiles(List.of(next), false).unchanged());
            List<LineageDocumentSelectionParam> selection =
                    store.snapshot().documents().values().stream()
                            .map(row -> new LineageDocumentSelectionParam(row.id(), row.hash()))
                            .toList();
            var preview = store.previewReassignment(selection, BusinessLine.STD);
            assertTrue(preview.canApply());
            store.reassign(selection, BusinessLine.STD, preview.previewToken());
            assertEquals(2, store.snapshot().documents().size());
            assertTrue(
                    store.snapshot().documents().keySet().stream()
                            .anyMatch(id -> id.startsWith("std:independent:")));
        }
    }

    @Test
    public void testBatchCollisionsRequireChoiceAndMultipleUpdatesAreAtomic() throws Exception {
        try (LineageServiceImpl store = store(temporary.newFile().toPath())) {
            ImportFile first = file("a/job.json", "S.A::C", "S.OUT::C", null);
            ImportFile second = file("b/job.json", "S.B::C", "S.TMP::C", null);
            var preview = store.importFiles(List.of(first, second), true);
            var candidate =
                    preview.issues().get(0).data().path("files").get(0).path("candidates").get(0);
            assertTrue(candidate.path("in_batch").asBoolean());
            assertEquals(1, candidate.path("removed_targets").asInt());
            assertEquals(1, candidate.path("added_targets").asInt());
            assertTrue(store.snapshot().documents().isEmpty());
            assertThrows(
                    LineageDataValidationException.class,
                    () -> store.importFiles(List.of(first, second), false));
            assertTrue(store.snapshot().documents().isEmpty());
            store.importFiles(List.of(first, choice(second, "add", null)), false);
            var snapshot = store.snapshot();
            var target = snapshot.documents().get("east:legacy:a/job.json");
            ImportFile third = file("c/job.json", "S.C::C", "S.OUT::C", null);
            assertThrows(
                    LineageDataValidationException.class,
                    () ->
                            store.importFiles(
                                    List.of(
                                            choice(third, "update", target),
                                            choice(second, "update", target)),
                                    false));
            assertSame(snapshot, store.snapshot());
            var duplicate =
                    assertThrows(
                            LineageDataValidationException.class,
                            () ->
                                    store.importFiles(
                                            List.of(
                                                    choice(first, "update", target),
                                                    choice(third, "update", target)),
                                            false));
            assertEquals("DUPLICATE_DATASET", duplicate.getIssues().get(0).code());
            ImportFile tampered =
                    new ImportFile(
                            BusinessLine.EAST,
                            third.filename(),
                            third.content(),
                            null,
                            null,
                            new ImportDecision("add", null, null, "wrong"));
            assertThrows(
                    LineageDataValidationException.class,
                    () -> store.importFiles(List.of(tampered), false));
            ImportFile cross =
                    new ImportFile(
                            BusinessLine.STD,
                            third.filename(),
                            third.content(),
                            null,
                            null,
                            new ImportDecision(
                                    "update",
                                    target.id(),
                                    target.hash(),
                                    LineageDigestUtils.sha256(third.content())));
            assertThrows(
                    LineageDataValidationException.class,
                    () -> store.importFiles(List.of(cross), false));
            ImportFile missing =
                    new ImportFile(
                            BusinessLine.EAST,
                            third.filename(),
                            third.content(),
                            null,
                            null,
                            new ImportDecision(
                                    "update",
                                    "missing",
                                    "x",
                                    LineageDigestUtils.sha256(third.content())));
            assertThrows(
                    LineageDataValidationException.class,
                    () -> store.importFiles(List.of(missing), false));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new ImportDecision("bad", null, null, null));
            assertEquals("review", new ImportDecision(" ", null, null, null).action());
        }
    }

    @Test
    public void testMoreThanOneHundredCollisionsAreAllReturnedInOnePreview() throws Exception {
        try (LineageServiceImpl store = store(temporary.newFile().toPath())) {
            List<ImportFile> originals = new ArrayList<>();
List<ImportFile> updates = new ArrayList<>();

            for (int n = 0; n < 105; n++) {
                originals.add(file("a/job" + n + ".json", "S.A::C", "S.OUT::C", null));
                updates.add(file("b/job" + n + ".json", "S.B::C", "S.OUT::C", null));
            }
            store.importFiles(originals, false);
            var preview = store.importFiles(updates, true);
            assertEquals(105, preview.issues().get(0).data().path("files").size());
            assertEquals(105, store.snapshot().documents().size());
            var formatted =
                    new ObjectMapper()
                            .writerWithDefaultPrettyPrinter()
                            .writeValueAsString(
                                    new ObjectMapper().readTree(originals.get(0).content()));
            var repeat =
                    new ImportFile(
                            BusinessLine.EAST,
                            "moved/JOB0.JSON",
                            formatted,
                            null,
                            null,
                            new ImportDecision(null, null, null, null));
            assertEquals(Long.valueOf(1), store.importFiles(List.of(repeat), false).unchanged());
        }
    }

    @Test
    public void testUploadChoicesSurviveSessionReloadAndDurableJobStaging() throws Exception {
        Path root = temporary.newFolder().toPath();
        try (LineageServiceImpl store = store(temporary.newFile().toPath());
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs)) {
            store.importFiles(List.of(file("a/job.json", "S.A::C", "S.OUT::C", null)), false);
            ImportFile next = file("b/job.json", "S.B::C", "S.TMP::C", null);
            byte[] bytes = next.content().getBytes(StandardCharsets.UTF_8);
            String id =
                    uploads.create(
                                    List.of(
                                            new LineageUploadFileParam(
                                                    next.filename(), bytes.length, 0)),
                                    BusinessLine.EAST)
                            .id();
            uploads.upload(id, 0, new ByteArrayInputStream(bytes), bytes.length);
            String preview = uploads.submit(id, true, jobs, List.of()).id();
            var checked = await(jobs, preview);
            assertEquals("IMPORT_NAME_CONFLICT", checked.result().issues().get(0).code());
            assertEquals(1, store.snapshot().documents().size());
            try (LineageUploadServiceImpl restored =
                    new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs)) {
                assertEquals("validated", restored.get(id).status());
                var choice =
                        new LineageImportDecisionParam(
                                next.filename(),
                                "add",
                                null,
                                null,
                                LineageDigestUtils.sha256(next.content()));
                // The preview already succeeded. Changed choices are validated by
                // the formal import without a second full dry-run task.
                String committed = restored.submit(id, false, jobs, List.of(choice)).id();
                assertNotEquals(preview, committed);
                var completed = await(jobs, committed);
                assertEquals("succeeded", completed.status());
                assertEquals(Long.valueOf(1), completed.result().added());
                assertEquals(2, store.snapshot().documents().size());
                assertEquals(committed, restored.submit(id, false, jobs, List.of(choice)).id());
            }
        }
    }

    @Test
    public void testUploadingDoesNotAllowUnknownDuplicateOrChangingInFlightChoices()
            throws Exception {
        LineageImportJobService jobs = org.mockito.Mockito.mock(LineageImportJobService.class);
        org.mockito.Mockito.when(jobs.get(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(
                        com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter
                                .jobStatus(Map.of("status", "running")));
        org.mockito.Mockito.when(
                        jobs.submitWithId(
                                org.mockito.ArgumentMatchers.anyString(),
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.anyBoolean(),
                                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(call -> call.getArgument(0));
        try (LineageServiceImpl store = store(temporary.newFile().toPath());
                LineageUploadServiceImpl uploads =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, store.repository(), jobs)) {
            byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
            String id =
                    uploads.create(
                                    List.of(
                                            new LineageUploadFileParam(
                                                    "job.json", bytes.length, 0)),
                                    BusinessLine.EAST)
                            .id();
            uploads.upload(id, 0, new ByteArrayInputStream(bytes), bytes.length);
            var choice = new LineageImportDecisionParam("job.json", "skip", null, null, "hash");
            assertThrows(
                    LineageUploadException.class,
                    () ->
                            uploads.submit(
                                    id,
                                    true,
                                    jobs,
                                    List.of(
                                            new LineageImportDecisionParam(
                                                    "other.json", "skip", null, null, "hash"))));
            assertThrows(
                    LineageUploadException.class,
                    () -> uploads.submit(id, true, jobs, List.of(choice, choice)));
            String submitted = uploads.submit(id, true, jobs, List.of()).id();
            assertEquals(uploads.get(id).jobId(), submitted);
            assertThrows(
                    LineageUploadException.class,
                    () -> uploads.submit(id, true, jobs, List.of(choice)));
            assertEquals(submitted, uploads.submit(id, true, jobs, List.of()).id());
        }
    }

    private static com.icbc.val.api.lineage.dto.LineageJobStatusDTO await(
            LineageImportJobServiceImpl jobs, String id) throws Exception {
        for (int i = 0; i < 500; i++) {
            var result = jobs.get(id);
            if (List.of("failed", "succeeded").contains(result.status())) {
                assertEquals(result.error(), "succeeded", result.status());
                return result;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Import task did not complete");
    }

    static ImportFile file(String filename, String source, String target, ImportDecision decision)
            throws Exception {
        String text =
                new ObjectMapper()
                        .writeValueAsString(
                                Map.of(
                                        "script_name",
                                        "job.sql",
                                        "derivations",
                                        List.of(
                                                Map.of(
                                                        "target",
                                                        target,
                                                        "sources",
                                                        List.of("<p>" + source),
                                                        "transform_logic",
                                                        Map.of("p", Map.of("expression", "C"))))));
        return new ImportFile(
                BusinessLine.EAST,
                filename,
                text,
                null,
                null,
                decision == null ? new ImportDecision(null, null, null, null) : decision);
    }

    static ImportFile choice(ImportFile file, String action, LineageStoredDocumentDO target) {
        return new ImportFile(
                file.line(),
                file.filename(),
                file.content(),
                file.stagedPath(),
                file.scope(),
                new ImportDecision(
                        action,
                        target == null ? null : target.id(),
                        target == null ? null : target.hash(),
                        LineageDigestUtils.sha256(file.content())));
    }

    static LineageServiceImpl store(Path path) {
        SQLiteDataSource data = new SQLiteDataSource();
        data.setUrl("jdbc:sqlite:" + path.toAbsolutePath());
        return new LineageServiceImpl(
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        data, "sqlite", ""),
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator()),
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty());
    }
}
