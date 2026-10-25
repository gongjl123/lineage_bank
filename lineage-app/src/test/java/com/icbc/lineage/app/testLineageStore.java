package com.icbc.lineage.app;

import com.icbc.lineage.api.ImportFile;
import com.icbc.lineage.api.ImportProgress;
import com.icbc.lineage.api.DocumentSelection;
import com.icbc.lineage.api.storage.LineageRepository;
import com.icbc.lineage.domain.catalog.NameDictionary;
import com.icbc.lineage.domain.catalog.TableNameMapper;
import com.icbc.lineage.domain.model.BusinessLine;
import com.icbc.lineage.infrastructure.json.LineageDocumentAdapter;
import com.icbc.lineage.infrastructure.json.LineageJsonParser;
import com.icbc.lineage.infrastructure.json.LineageSchemaValidator;
import com.icbc.lineage.infrastructure.json.LineageSemanticValidator;
import com.icbc.lineage.infrastructure.sql.DruidValueLineageDecider;
import com.icbc.lineage.infrastructure.storage.JdbcLineageRepository;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class testLineageStore {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void importsIncrementallyUpdatesAndRestoresHistory() throws Exception {
        Path database = temporary.newFile("store.sqlite3").toPath();
        LineageStore store = store(repository(database));

        Map<String, Object> first = store.importFiles(List.of(file("first", "S.B::X", "S.A::X")), false);
        assertEquals(1, first.get("changed"));
        assertEquals(1, first.get("added"));
        assertEquals(0, first.get("updated"));
        assertEquals(1, store.snapshot().documents().size());
        Map<String, Object> second = store.importFiles(List.of(file("second", "S.C::X", "S.B::X")), false);
        assertEquals(1, second.get("changed"));
        assertEquals(2, store.snapshot().documents().size());
        assertEquals(List.of("table:S.A", "table:S.B", "table:S.C"),
                store.snapshot().raw().tablePath("table:S.A", "table:S.C", "downstream", 20).get("path"));

        Map<String, Object> unchanged = store.importFiles(List.of(file("first", "S.B::X", "S.A::X")), false);
        assertEquals(0, unchanged.get("changed"));
        assertEquals(1, unchanged.get("unchanged"));
        Object oldSnapshot = store.snapshot();
        Map<String, Object> validation = store.importFiles(List.of(fileWithIssue()), true);
        assertEquals(true, validation.get("dry_run"));
        assertTrue(oldSnapshot == store.snapshot());

        Map<String, Object> update = store.importFiles(List.of(file("first", "S.B::X", "S.NEW::X")), false);
        assertEquals(1, update.get("updated"));
        assertEquals(2, store.snapshot().documents().size());
        assertThrows(IllegalArgumentException.class, () -> store.snapshot().raw().node("table:S.A"));
        assertEquals(2, store.documents("", "", 0, 20).get("total"));
        assertEquals(1, store.documents("east", "first", 0, 20).get("total"));
        assertTrue(store.document("east:first", false).containsKey("content"));
        assertTrue(store.document("east:first", true).containsKey("content"));
        assertThrows(IllegalArgumentException.class, () -> store.document("missing", false));
        assertEquals("sqlite", store.backend());
        assertEquals(7, store.schemaVersion());
        assertTrue(store.tableNameMapper().mappings().isEmpty());
        assertTrue(store.nameDictionary().entries().isEmpty());
        String firstHash = store.snapshot().documents().get("east:first").hash();
        assertEquals(1, store.previewReassignment(
                List.of(new DocumentSelection("east:first", "stale")), BusinessLine.STANDARD).get("stale"));
        assertThrows(IllegalArgumentException.class, () -> store.previewReassignment(List.of(
                new DocumentSelection("east:first", firstHash), new DocumentSelection("east:first", firstHash)),
                BusinessLine.STANDARD));
        List<DocumentSelection> selected = List.of(new DocumentSelection("east:first", firstHash));
        Map<String, Object> preview = store.previewReassignment(selected, BusinessLine.STANDARD);
        assertEquals(true, preview.get("can_apply"));
        assertThrows(IllegalArgumentException.class,
                () -> store.reassign(selected, BusinessLine.STANDARD, "wrong-token"));
        assertEquals(1, store.reassign(selected, BusinessLine.STANDARD,
                String.valueOf(preview.get("preview_token"))).get("changed"));
        assertFalse(store.snapshot().documents().containsKey("east:first"));
        assertTrue(store.snapshot().documents().containsKey("standard:first"));
        assertEquals(1, store.previewReassignment(List.of(new DocumentSelection("standard:first", firstHash)),
                BusinessLine.STANDARD).get("unchanged"));
        store.close();

        LineageStore reopened = store(repository(database));
        assertEquals(2, reopened.snapshot().documents().size());
        assertEquals(1, reopened.deleteDocuments(new LineageStore.CollectionIds(List.of("standard:first"))).get("changed"));
        assertEquals(1, reopened.snapshot().documents().size());
        assertEquals(0, reopened.deleteDocuments(new LineageStore.CollectionIds(List.of("missing"))).get("changed"));
        reopened.close();
    }

    @Test
    public void duplicateBatchAndRepositoryFailureLeaveSnapshotUntouched() {
        LineageRepository repository = mock(LineageRepository.class);
        when(repository.loadTableNameMapper(any())).thenReturn(TableNameMapper.empty());
        when(repository.loadNameDictionary(any())).thenReturn(NameDictionary.empty());
        when(repository.loadDocuments()).thenReturn(List.of());
        when(repository.schemaVersion()).thenReturn(7);
        when(repository.backend()).thenReturn("sqlite");
        LineageStore store = store(repository);

        assertThrows(IllegalArgumentException.class, () -> store.importFiles(
                List.of(file("same", "S.B::X", "S.A::X"), file("same", "S.C::X", "S.B::X")), false));
        assertTrue(store.snapshot().documents().isEmpty());

        doThrow(new RuntimeException("simulated commit failure")).when(repository).replaceAll(any(), any(), any(), any());
        assertThrows(RuntimeException.class,
                () -> store.importFiles(List.of(file("failed", "S.B::X", "S.A::X")), false));
        assertTrue(store.snapshot().documents().isEmpty());
        assertFalse(store.snapshot().mapped().stats().isEmpty());
    }

    @Test
    public void reportsRealPhasesWithoutPublishingBeforeCommit() throws Exception {
        try (LineageStore store = store(repository(temporary.newFile("progress.sqlite3").toPath()))) {
            List<ImportFile> files = List.of(file("one", "S.B::X", "S.A::X"), file("two", "S.C::X", "S.B::X"));
            List<ImportProgress> progress = new ArrayList<>();
            store.importFiles(files, false, event -> {
                progress.add(event);
                assertTrue("Online snapshot must remain unchanged until commit", store.snapshot().documents().isEmpty());
            });
            assertEquals(List.of("validating", "building", "writing", "committing"),
                    progress.stream().map(ImportProgress::phase).distinct().toList());
            assertTrue(progress.stream().anyMatch(p -> p.phase().equals("validating") && p.completed() == 1 && p.total() == 2));
            assertTrue(progress.stream().anyMatch(p -> p.phase().equals("validating") && p.completed() == 2 && p.total() == 2));
            assertTrue(progress.stream().filter(p -> !p.phase().equals("validating")).allMatch(p -> p.total() == 0));
            assertEquals(2, store.snapshot().documents().size());

            progress.clear();
            var snapshot = store.snapshot();
            Map<String, Object> preview = store.importFiles(List.of(fileWithIssue()), true, progress::add);
            assertTrue(snapshot == store.snapshot());
            assertEquals(List.of("validating"), progress.stream().map(ImportProgress::phase).distinct().toList());
            assertEquals(true, preview.get("graph_analysis_pending"));
            assertEquals(false, preview.get("graph_rebuilt"));
            assertEquals("document_structure_and_semantics", preview.get("validation_scope"));
            assertEquals(2, ((Map<?, ?>) preview.get("stats")).get("documents"));
            assertTrue(((Number) preview.get("issues_returned")).intValue() > 0);

            progress.clear();
            Map<String, Object> unchanged = store.importFiles(files, false, progress::add);
            assertTrue(snapshot == store.snapshot());
            assertEquals(false, unchanged.get("graph_rebuilt"));
            assertEquals(2L, progress.stream().filter(p -> p.message().contains("跳过")).count());
            assertEquals(List.of("validating"), progress.stream().map(ImportProgress::phase).distinct().toList());

            progress.clear();
            assertThrows(IllegalArgumentException.class, () -> store.importFiles(List.of(files.get(0), files.get(0)), false, progress::add));
            assertTrue(progress.stream().allMatch(p -> p.phase().equals("validating")));
            assertEquals(2, store.snapshot().documents().size());
        }
    }

    @Test
    public void validationAndUnchangedImportsNeverAnalyzeSql() throws Exception {
        var analyses = new java.util.concurrent.atomic.AtomicInteger();
        LineageDocumentAdapter adapter = new LineageDocumentAdapter(new LineageJsonParser(),
                new LineageSchemaValidator(), new LineageSemanticValidator());
        try (LineageStore store = new LineageStore(repository(temporary.newFile("no-rebuild.sqlite3").toPath()),
                adapter, relation -> { analyses.incrementAndGet(); return true; },
                TableNameMapper.empty(), NameDictionary.empty())) {
            List<ImportFile> files = List.of(file("one", "S.B::X", "S.A::X"));
            store.importFiles(files, true);
            assertEquals(0, analyses.get());
            assertTrue(store.snapshot().documents().isEmpty());
            store.importFiles(files, false);
            int afterImport = analyses.get();
            assertTrue(afterImport > 0);
            var snapshot = store.snapshot();
            store.importFiles(files, false);
            store.importFiles(files, true);
            assertEquals(afterImport, analyses.get());
            assertTrue(snapshot == store.snapshot());
            store.importFiles(List.of(fileWithIssue()), false);
            var issues = store.snapshot().documents().get("east:review").issues();
            assertFalse(issues.isEmpty());
            assertTrue(issues.stream().allMatch(issue -> issue.document().equals("east:review")));
        }
    }

    @Test
    public void persistsFallbackRelationsAndClearsReviewAfterAValidIncrementalUpdate() throws Exception {
        Path database = temporary.newFile("fallback.sqlite3").toPath();
        ImportFile invalidSql = file("fallback", "S.B::X", "S.A::X");
        String content = invalidSql.content().replace("\"expression\":\"S.X\"",
                "\"expression\":\"S.X\",\"sql_fragment\":\"SELECT ( FROM\"");
        ImportFile input = new ImportFile(BusinessLine.EAST, invalidSql.filename(), content);
        LineageStore store = store(repository(database));
        store.importFiles(List.of(input), true);
        assertTrue(store.snapshot().documents().isEmpty());
        store.importFiles(List.of(input), false);
        assertTrue(store.snapshot().raw().valueEdge("column:S.A::X", "column:S.B::X"));
        assertEquals(1L, store.snapshot().raw().issues().stream()
                .filter(i -> i.code().equals("SQL_ANALYSIS_FALLBACK")).count());
        store.close();

        LineageStore reopened = store(repository(database));
        assertTrue(reopened.snapshot().raw().valueEdge("column:S.A::X", "column:S.B::X"));
        Map<?, ?> evidence = (Map<?, ?>) ((List<?>) reopened.snapshot().mapped()
                .evidence("column:S.B::X", "", "", 0, 10, "").get("items")).get(0);
        assertEquals("parse_failed", ((Map<?, ?>) evidence.get("sql_analysis")).get("reason"));
        assertEquals(1L, reopened.snapshot().mapped().issues().stream()
                .filter(i -> i.code().equals("SQL_ANALYSIS_FALLBACK")).count());
        String fixed = content.replace("SELECT ( FROM", "SELECT A.X AS X FROM S.A A");
        assertEquals(1, reopened.importFiles(List.of(new ImportFile(BusinessLine.EAST,
                invalidSql.filename(), fixed)), false).get("updated"));
        assertFalse(reopened.snapshot().raw().issues().stream()
                .anyMatch(i -> i.code().equals("SQL_ANALYSIS_FALLBACK")));
        reopened.close();
    }

    private LineageStore store(LineageRepository repository) {
        LineageDocumentAdapter adapter = new LineageDocumentAdapter(new LineageJsonParser(),
                new LineageSchemaValidator(), new LineageSemanticValidator());
        return new LineageStore(repository, adapter, new DruidValueLineageDecider(),
                TableNameMapper.empty(), NameDictionary.empty());
    }

    private JdbcLineageRepository repository(Path database) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        return new JdbcLineageRepository(dataSource, "sqlite", "");
    }

    private ImportFile file(String id, String target, String source) {
        String content = "{\"schema_version\":\"1.0\",\"dataset_id\":\"" + id
                + "\",\"script_name\":\"sample.sql\",\"derivations\":[{\"target\":\"" + target
                + "\",\"sources\":[{\"kind\":\"column\",\"ref\":\"" + source
                + "\",\"path\":\"path\"}],\"transform_logic\":{\"path\":{\"expression\":\"S.X\"}}}]}";
        return new ImportFile(BusinessLine.EAST, id + ".json", content);
    }

    private ImportFile fileWithIssue() {
        String content = "{\"schema_version\":\"1.0\",\"dataset_id\":\"review\","
                + "\"script_name\":\"review.sql\",\"derivations\":[{\"target\":\"S.D::X\","
                + "\"sources\":[],\"transform_logic\":{\"path\":{\"expression\":\"1\"}}}]}";
        return new ImportFile(BusinessLine.EAST, "review.json", content);
    }
}
