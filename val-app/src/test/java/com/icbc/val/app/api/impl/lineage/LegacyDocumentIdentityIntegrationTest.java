package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class LegacyDocumentIdentityIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testMovedLegacyUpdatesOneRecordAndKeepsIdentityAfterRestartAndReassignment()
            throws Exception {
        Path database = temporary.newFile("moved.sqlite3").toPath();
        String id = "ybt:legacy:old/job.json";
        ImportFile first = legacy(BusinessLine.YBT, "old/job.json", "scripts/JOB.SQL", "S.OLD::C");
        ImportFile moved =
                legacy(BusinessLine.YBT, "new\\JOB.JSON", "new-scripts\\job.sql", "S.NEW::C");
        try (LineageServiceImpl store = store(database)) {
            wire(store.importFiles(List.of(first), false));
            var snapshot = store.snapshot();
            Map<String, Object> preview = wire(store.importFiles(List.of(moved), true));
            assertEquals(0, preview.get("added"));
            assertEquals(1, preview.get("updated"));
            assertSame(snapshot, store.snapshot());
            Map<String, Object> result = wire(store.importFiles(List.of(moved), false));
            assertEquals(0, result.get("added"));
            assertEquals(1, result.get("updated"));
            assertEquals(1, store.snapshot().documents().size());
            LineageStoredDocumentDO saved = store.snapshot().documents().get(id);
            assertEquals("old/job.json", saved.filename());
            assertEquals(
                    "legacy:old/job.json",
                    saved.normalized().metadata().get("original_dataset_id"));
            assertTrue(store.snapshot().raw().valueEdge("column:S.NEW::C", "column:S.OUT::C"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.snapshot().raw().node("table:S.OLD"));
            assertEquals(1, wire(store.importFiles(List.of(moved), false)).get("unchanged"));
            ImportFile anotherDirectory =
                    new ImportFile(BusinessLine.YBT, "third/job.json", moved.content());
            assertEquals(
                    1, wire(store.importFiles(List.of(anotherDirectory), true)).get("unchanged"));
            String formatted =
                    new ObjectMapper()
                            .writerWithDefaultPrettyPrinter()
                            .writeValueAsString(new ObjectMapper().readTree(moved.content()));
            ImportFile formattingOnly =
                    new ImportFile(BusinessLine.YBT, "fourth/job.json", formatted);
            snapshot = store.snapshot();
            assertEquals(
                    1, wire(store.importFiles(List.of(formattingOnly), true)).get("unchanged"));
            assertEquals(
                    1, wire(store.importFiles(List.of(formattingOnly), false)).get("unchanged"));
            assertSame(snapshot, store.snapshot());
            assertEquals(saved.hash(), store.snapshot().documents().get(id).hash());
        }
        try (LineageServiceImpl reopened = store(database)) {
            assertEquals(1, reopened.snapshot().documents().size());
            assertEquals(1, wire(reopened.importFiles(List.of(moved), false)).get("unchanged"));
            for (BusinessLine target :
                    List.of(BusinessLine.EAST, BusinessLine.STD, BusinessLine.YBT)) {
                LineageStoredDocumentDO current =
                        reopened.snapshot().documents().values().iterator().next();
                List<LineageDocumentSelectionParam> selection =
                        List.of(new LineageDocumentSelectionParam(current.id(), current.hash()));
                var preview = wire(reopened.previewReassignment(selection, target));
                assertTrue((Boolean) preview.get("canApply"));
                wire(reopened.reassign(selection, target, preview.get("previewToken").toString()));
                assertTrue(
                        reopened.snapshot()
                                .documents()
                                .containsKey(target.code() + ":legacy:old/job.json"));
            }
            assertEquals(1, wire(reopened.importFiles(List.of(moved), false)).get("unchanged"));
        }
    }

    @Test
    public void testDuplicateAliasesAbortWholeBatchInPreviewAndCommit() throws Exception {
        Path database = temporary.newFile("duplicate.sqlite3").toPath();
        ImportFile first = legacy(BusinessLine.YBT, "a/job.json", "job.sql", "S.OLD::C");
        ImportFile moved = legacy(BusinessLine.YBT, "b/JOB.JSON", "dir/JOB.SQL", "S.NEW::C");
        ImportFile unrelated = legacy(BusinessLine.YBT, "other.json", "other.sql", "S.OTHER::C");
        try (LineageServiceImpl store = store(database)) {
            for (boolean dryRun : List.of(true, false)) {
                LineageDataValidationException error =
                        assertThrows(
                                LineageDataValidationException.class,
                                () ->
                                        wire(
                                                store.importFiles(
                                                        List.of(unrelated, first, moved), dryRun)));
                assertEquals("DUPLICATE_DATASET", error.getIssues().get(0).code());
                assertEquals("b/JOB.JSON", error.getIssues().get(0).document());
                assertTrue(store.snapshot().documents().isEmpty());
            }
            wire(store.importFiles(List.of(first), false));
            var snapshot = store.snapshot();
            for (boolean dryRun : List.of(true, false)) {
                assertThrows(
                        LineageDataValidationException.class,
                        () -> wire(store.importFiles(List.of(unrelated, moved, first), dryRun)));
                assertSame(snapshot, store.snapshot());
            }
        }
        try (LineageServiceImpl reopened = store(database)) {
            assertEquals(1, reopened.snapshot().documents().size());
            assertEquals(
                    "S.OLD::C",
                    reopened.snapshot()
                            .documents()
                            .values()
                            .iterator()
                            .next()
                            .normalized()
                            .derivations()
                            .get(0)
                            .sources()
                            .get(0)
                            .ref());
        }
    }

    @Test
    public void testKeepsBusinessLinesSplitFilesDifferentScriptsAndExplicitDatasetIdsSeparate()
            throws Exception {
        try (LineageServiceImpl store = store(temporary.newFile("distinct.sqlite3").toPath())) {
            List<ImportFile> files =
                    List.of(
                            legacy(BusinessLine.YBT, "a/part1.json", "job.sql", "S.A::C"),
                            legacy(BusinessLine.YBT, "b/part2.json", "job.sql", "S.A::C"),
                            legacy(BusinessLine.YBT, "c/part1.json", "other.sql", "S.A::C"),
                            legacy(BusinessLine.EAST, "d/part1.json", "job.sql", "S.A::C"),
                            standard(BusinessLine.YBT, "e/part1.json", "legacy:explicit-one"),
                            standard(BusinessLine.YBT, "f/part1.json", "legacy:explicit-two"));
            assertEquals(6, wire(store.importFiles(files, true)).get("added"));
            assertEquals(6, wire(store.importFiles(files, false)).get("added"));
            assertEquals(6, store.snapshot().documents().size());
            assertEquals(6, wire(store.importFiles(files, false)).get("unchanged"));
            assertEquals(
                    1,
                    wire(store.importFiles(
                                    List.of(
                                            standard(
                                                    BusinessLine.YBT,
                                                    "moved/part1.json",
                                                    "legacy:explicit-one")),
                                    false))
                            .get("unchanged"));
        }
    }

    @Test
    public void testAmbiguousHistoricalCopiesRequireExactPathAndAreNeverAutomaticallyDeleted()
            throws Exception {
        List<LineageStoredDocumentDO> historical = new ArrayList<>();
        List<ImportFile> files =
                List.of(
                        legacy(BusinessLine.YBT, "old/job.json", "job.sql", "S.OLD::C"),
                        legacy(BusinessLine.YBT, "new/job.json", "job.sql", "S.NEW::C"));
        for (ImportFile file : files) {
            try (LineageServiceImpl single = store(temporary.newFile().toPath())) {
                wire(single.importFiles(List.of(file), false));
                historical.addAll(single.snapshot().documents().values());
            }
        }
        LineageRepository repository = mock(LineageRepository.class);
        var revision =
                new com.icbc.val.domain.model.lineage.DatabaseRevision("test", 0, 0, 0, "initial");
        when(repository.revision()).thenReturn(revision);
        when(repository.loadState(org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(
                        new com.icbc.val.domain.model.lineage.LoadedState(
                                revision,
                                historical,
                                new com.icbc.val.domain.model.lineage.catalog.CatalogBundle(
                                        TableNameMapper.empty(), NameDictionary.empty())));
        when(repository.acquireWrite(
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(
                        call ->
                                new com.icbc.val.domain.model.lineage.WriteLease(
                                        call.getArgument(0), 1, call.getArgument(1)));
        when(repository.renewWrite(any())).thenReturn(true);
        when(repository.loadTableNameMapper(any())).thenReturn(TableNameMapper.empty());
        when(repository.loadNameDictionary(any())).thenReturn(NameDictionary.empty());
        try (LineageServiceImpl store = store(repository)) {
            var snapshot = store.snapshot();
            for (boolean dryRun : List.of(true, false)) {
                LineageDataValidationException error =
                        assertThrows(
                                LineageDataValidationException.class,
                                () ->
                                        wire(
                                                store.importFiles(
                                                        List.of(
                                                                legacy(
                                                                        BusinessLine.YBT,
                                                                        "third/job.json",
                                                                        "job.sql",
                                                                        "S.LATEST::C")),
                                                        dryRun)));
                assertEquals("AMBIGUOUS_DOCUMENT", error.getIssues().get(0).code());
                assertEquals(
                        List.of("ybt:legacy:new/job.json", "ybt:legacy:old/job.json"),
                        error.getIssues().get(0).data().get("candidates"));
                assertSame(snapshot, store.snapshot());
            }
            assertEquals(2, wire(store.importFiles(files, false)).get("unchanged"));
            assertEquals(2, store.snapshot().documents().size());
            verify(repository, never()).applyChanges(any(), any(), any(), any(), any(), any());
        }
    }

    @Test
    public void testReassignmentRejectsDuplicatesInTargetAndWithinSelection() throws Exception {
        try (LineageServiceImpl store = store(temporary.newFile("reassign.sqlite3").toPath())) {
            wire(
                    store.importFiles(
                            List.of(
                                    legacy(BusinessLine.YBT, "a/job.json", "job.sql", "S.A::C"),
                                    legacy(
                                            BusinessLine.EAST,
                                            "b/JOB.JSON",
                                            "dir/JOB.SQL",
                                            "S.B::C"),
                                    standard(BusinessLine.YBT, "x.json", "explicit"),
                                    standard(BusinessLine.EAST, "y.json", "explicit")),
                            false));
            List<LineageDocumentSelectionParam> legacy =
                    store.snapshot().documents().values().stream()
                            .filter(item -> item.id().contains(":legacy:"))
                            .map(item -> new LineageDocumentSelectionParam(item.id(), item.hash()))
                            .toList();
            for (BusinessLine target : List.of(BusinessLine.STD, BusinessLine.YBT)) {
                Map<String, Object> preview = wire(store.previewReassignment(legacy, target));
                assertEquals(1, preview.get("conflicts"));
                assertFalse((Boolean) preview.get("canApply"));
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                wire(
                                        store.reassign(
                                                legacy,
                                                target,
                                                preview.get("previewToken").toString())));
            }
            List<LineageDocumentSelectionParam> explicit =
                    store.snapshot().documents().values().stream()
                            .filter(item -> item.id().endsWith(":explicit"))
                            .map(item -> new LineageDocumentSelectionParam(item.id(), item.hash()))
                            .toList();
            assertEquals(
                    1,
                    wire(store.previewReassignment(explicit, BusinessLine.STD)).get("conflicts"));
            assertEquals(
                    1,
                    wire(store.previewReassignment(explicit, BusinessLine.YBT)).get("conflicts"));
            assertEquals(4, store.snapshot().documents().size());
        }
    }

    private LineageServiceImpl store(Path database) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        return store(
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        dataSource, "sqlite", ""));
    }

    private LineageServiceImpl store(LineageRepository repository) {
        return new LineageServiceImpl(
                repository,
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator()),
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty());
    }

    private ImportFile legacy(BusinessLine line, String filename, String scriptName, String source)
            throws Exception {
        String content =
                new ObjectMapper()
                        .writeValueAsString(
                                Map.of(
                                        "script_name",
                                        scriptName,
                                        "derivations",
                                        List.of(
                                                Map.of(
                                                        "target",
                                                        "S.OUT::C",
                                                        "sources",
                                                        List.of("<p>" + source),
                                                        "transform_logic",
                                                        Map.of("p", Map.of("expression", "C"))))));
        return new ImportFile(line, filename, content);
    }

    private ImportFile standard(BusinessLine line, String filename, String id) throws Exception {
        String content =
                new ObjectMapper()
                        .writeValueAsString(
                                Map.of(
                                        "schema_version",
                                        "1.0",
                                        "dataset_id",
                                        id,
                                        "script_name",
                                        "job.sql",
                                        "derivations",
                                        List.of()));
        return new ImportFile(line, filename, content);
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
