package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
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

public class LineageServiceImplIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testUsesSqlMappingsDuringImportAndReleasesThemAfterPublication() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile("direct-mapping.sqlite3"));
        try (var repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "")) {
            var seed = store(repository);
            QueryProjectionFixture.prepare(source, seed);
            try (var connection = source.getConnection();
                    var sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO fsis_table_mappings VALUES('S.A','BUS.A','[]')");
            }
            var reads =
                    new com.icbc.val.infrastructure.lineage.repository.impl
                            .LineageReadRepositoryImpl(
                            source,
                            com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                    source),
                            new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                    source),
                            "sqlite",
                            "",
                            "",
                            new LineageReadLimitsDO(10000, 16777216, 30));
            var adapter =
                    new LineageDocumentConverter(
                            new LineageJsonParser(),
                            new LineageSchemaValidator(),
                            new LineageSemanticValidator());
            var transport =
                    mock(
                            LineageRepository.class,
                            org.mockito.AdditionalAnswers.delegatesTo(repository));
            var service =
                    new LineageServiceImpl(
                            transport,
                            adapter,
                            new DruidValueLineageDecider(),
                            TableNameMapper.empty(),
                            NameDictionary.empty(),
                            "on-demand",
                            reads,
                            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO
                                    .defaults());
            assertEquals(0, catalogCount(source));
            assertEquals(0, service.snapshot().catalogVersion());
            assertTrue(service.snapshot().catalog().mapper().mappings().isEmpty());
            org.mockito.Mockito.clearInvocations(transport);
            assertEquals("BUS.A", service.tableNameMapper().mappedTable("S.A"));
            assertEquals(1, service.catalogs().content().get("mappings").size());
            org.mockito.Mockito.verify(transport, org.mockito.Mockito.never()).loadState(false);
            assertEquals(
                    Long.valueOf(1),
                    service.importFiles(List.of(file("direct", "S.B::X", "S.A::X")), false)
                            .added());
            org.mockito.Mockito.verify(transport).loadForPublication(any(), any());
            assertEquals(0, catalogCount(source));
            assertTrue(service.snapshot().catalog().mapper().mappings().isEmpty());
            try (var connection = source.getConnection();
                    var sql = connection.createStatement();
                    var rows =
                            sql.executeQuery(
                                    "SELECT count(*) FROM query_nodes WHERE id='table:BUS.A'")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            var patch =
                    Map.<String, Object>of(
                            "format_version",
                            1,
                            "mappings",
                            List.of(Map.of("source", "S.A", "target", "BUS.NEW")));
            assertTrue(
                    service.publishCatalog(patch, service.previewCatalog(patch).previewToken())
                            .changed());
            assertEquals("BUS.NEW", service.tableNameMapper().mappedTable("S.A"));
            assertTrue(service.snapshot().catalog().mapper().mappings().isEmpty());
            assertEquals(1, catalogCount(source));
        }
    }

    @Test
    public void testImportsIncrementallyUpdatesAndRestoresHistory() throws Exception {
        Path database = temporary.newFile("store.sqlite3").toPath();
        LineageServiceImpl store = store(repository(database));

        Map<String, Object> first =
                wire(store.importFiles(List.of(file("first", "S.B::X", "S.A::X")), false));
        assertEquals(1, first.get("changed"));
        assertEquals(1, first.get("added"));
        assertEquals(0, first.get("updated"));
        assertEquals(1, store.snapshot().documents().size());
        Map<String, Object> second =
                wire(store.importFiles(List.of(file("second", "S.C::X", "S.B::X")), false));
        assertEquals(1, second.get("changed"));
        assertEquals(2, store.snapshot().documents().size());
        assertEquals(
                List.of("table:S.A", "table:S.B", "table:S.C"),
                store.snapshot()
                        .raw()
                        .tablePath("table:S.A", "table:S.C", "downstream", 20)
                        .get("path"));

        Map<String, Object> unchanged =
                wire(store.importFiles(List.of(file("first", "S.B::X", "S.A::X")), false));
        assertEquals(0, unchanged.get("changed"));
        assertEquals(1, unchanged.get("unchanged"));
        Object oldSnapshot = store.snapshot();
        Map<String, Object> validation = wire(store.importFiles(List.of(fileWithIssue()), true));
        assertTrue((Boolean) validation.get("dryRun"));
        assertTrue(oldSnapshot == store.snapshot());

        Map<String, Object> update =
                wire(store.importFiles(List.of(file("first", "S.B::X", "S.NEW::X")), false));
        assertEquals(1, update.get("updated"));
        assertEquals(2, store.snapshot().documents().size());
        assertThrows(
                IllegalArgumentException.class, () -> store.snapshot().raw().node("table:S.A"));
        assertEquals(2, page(wire(store.documents("", "", "", 0, 20))).get("totalNum"));
        assertEquals(1, page(wire(store.documents("east", "", "first", 0, 20))).get("totalNum"));
        assertTrue(wire(store.document("east:first", false)).containsKey("content"));
        assertTrue(wire(store.document("east:first", true)).containsKey("content"));
        assertThrows(IllegalArgumentException.class, () -> wire(store.document("missing", false)));
        assertEquals("sqlite", store.repository().backend());
        assertEquals(
                com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION,
                store.repository().schemaVersion());
        assertTrue(store.tableNameMapper().mappings().isEmpty());
        assertTrue(store.snapshot().catalog().dictionary().entries().isEmpty());
        String firstHash = store.snapshot().documents().get("east:first").hash();
        assertEquals(
                1,
                wire(store.previewReassignment(
                                List.of(new LineageDocumentSelectionParam("east:first", "stale")),
                                BusinessLine.STANDARD))
                        .get("stale"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                store.previewReassignment(
                                        List.of(
                                                new LineageDocumentSelectionParam(
                                                        "east:first", firstHash),
                                                new LineageDocumentSelectionParam(
                                                        "east:first", firstHash)),
                                        BusinessLine.STANDARD)));
        List<LineageDocumentSelectionParam> selected =
                List.of(new LineageDocumentSelectionParam("east:first", firstHash));
        Map<String, Object> preview =
                wire(store.previewReassignment(selected, BusinessLine.STANDARD));
        assertTrue((Boolean) preview.get("canApply"));
        assertThrows(
                IllegalArgumentException.class,
                () -> wire(store.reassign(selected, BusinessLine.STANDARD, "wrong-token")));
        assertEquals(
                1,
                wire(store.reassign(
                                selected,
                                BusinessLine.STANDARD,
                                String.valueOf(preview.get("previewToken"))))
                        .get("changed"));
        assertFalse(store.snapshot().documents().containsKey("east:first"));
        assertTrue(store.snapshot().documents().containsKey("standard:first"));
        assertEquals(
                1,
                wire(store.previewReassignment(
                                List.of(
                                        new LineageDocumentSelectionParam(
                                                "standard:first", firstHash)),
                                BusinessLine.STANDARD))
                        .get("unchanged"));
        store.close();

        LineageServiceImpl reopened = store(repository(database));
        assertEquals(2, reopened.snapshot().documents().size());
        assertEquals(
                1,
                wire(reopened.deleteDocuments(new LineageDocumentIds(List.of("standard:first"))))
                        .get("changed"));
        assertEquals(1, reopened.snapshot().documents().size());
        assertEquals(
                0,
                wire(reopened.deleteDocuments(new LineageDocumentIds(List.of("missing"))))
                        .get("changed"));
        reopened.close();
    }

    @Test
    public void testDuplicateBatchAndRepositoryFailureLeaveSnapshotUntouched() {
        LineageRepository repository = mock(LineageRepository.class);
        when(repository.loadTableNameMapper(any())).thenReturn(TableNameMapper.empty());
        when(repository.loadNameDictionary(any())).thenReturn(NameDictionary.empty());
        var revision =
                new com.icbc.val.domain.model.lineage.DatabaseRevision("test", 0, 0, 0, "initial");
        when(repository.revision()).thenReturn(revision);
        when(repository.loadState(org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(
                        new com.icbc.val.domain.model.lineage.LoadedState(
                                revision,
                                List.of(),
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
        when(repository.schemaVersion()).thenReturn(7);
        when(repository.backend()).thenReturn("sqlite");
        LineageServiceImpl store = store(repository);

        assertThrows(
                com.icbc.val.common.exception.LineageDataValidationException.class,
                () ->
                        wire(
                                store.importFiles(
                                        List.of(
                                                file("same", "S.B::X", "S.A::X"),
                                                file("same", "S.C::X", "S.B::X")),
                                        false)));
        assertTrue(store.snapshot().documents().isEmpty());

        doThrow(new RuntimeException("simulated commit failure"))
                .when(repository)
                .applyChanges(any(), any(), any(), any(), any(), any());
        assertThrows(
                RuntimeException.class,
                () -> wire(store.importFiles(List.of(file("failed", "S.B::X", "S.A::X")), false)));
        assertTrue(store.snapshot().documents().isEmpty());
        assertFalse(store.snapshot().mapped().stats().isEmpty());
    }

    @Test
    public void testMixedPreviewCountsEachFileAndPreservesCommittedDocuments() throws Exception {
        try (var store = store(repository(temporary.newFile("mixed-preview.sqlite3").toPath()))) {
            var existing = file("existing", "S.B::X", "S.A::X");
            store.importFiles(List.of(existing), false);
            var committed = store.snapshot();
            var blank = new ImportFile(BusinessLine.EAST, "blank.json", "\uFEFF \t");
            var incoming = file("incoming", "S.C::X", "S.B::X");
            List<ImportProgress> events = new ArrayList<>();
            var result = store.importFiles(List.of(blank, existing, incoming), true, events::add);

            assertEquals(Long.valueOf(1), result.added());
            assertEquals(Long.valueOf(1), result.unchanged());
            assertEquals(List.of("blank.json"), result.skippedEmptyFiles());
            assertEquals(List.of(0L, 0L, 1L, 1L, 1L, 2L, 2L, 2L, 3L),
                    events.stream().map(ImportProgress::completed).toList());
            assertTrue(events.stream().allMatch(event -> event.total() == 3));
            org.junit.Assert.assertSame(committed, store.snapshot());
        }
    }

    @Test
    public void testReportsRealPhasesWithoutPublishingBeforeCommit() throws Exception {
        try (LineageServiceImpl store =
                store(repository(temporary.newFile("progress.sqlite3").toPath()))) {
            List<ImportFile> files =
                    List.of(file("one", "S.B::X", "S.A::X"), file("two", "S.C::X", "S.B::X"));
            List<ImportProgress> progress = new ArrayList<>();
            wire(
                    store.importFiles(
                            files,
                            false,
                            event -> {
                                progress.add(event);
                                assertTrue(
                                        "Online snapshot must remain unchanged until commit",
                                        store.snapshot().documents().isEmpty());
                            }));
            assertEquals(
                    List.of("validating", "building", "writing", "committing"),
                    progress.stream().map(ImportProgress::phase).distinct().toList());
            assertTrue(
                    progress.stream()
                            .anyMatch(
                                    p ->
                                            "validating".equals(p.phase())
                                                    && p.completed() == 1
                                                    && p.total() == 2));
            assertTrue(
                    progress.stream()
                            .anyMatch(
                                    p ->
                                            "validating".equals(p.phase())
                                                    && p.completed() == 2
                                                    && p.total() == 2));
            assertTrue(
                    progress.stream()
                            .filter(p -> List.of("building", "committing").contains(p.phase()))
                            .allMatch(p -> p.total() == 0));
            assertTrue(
                    progress.stream()
                            .anyMatch(
                                    p ->
                                            "writing".equals(p.phase())
                                                    && p.completed() > 0
                                                    && p.total() >= p.completed()));
            assertTrue(
                    progress.stream()
                            .anyMatch(
                                    p ->
                                            "writing".equals(p.phase())
                                                    && p.total() > 0
                                                    && p.completed() == p.total()));
            assertEquals(2, store.snapshot().documents().size());

            progress.clear();
            var snapshot = store.snapshot();
            Map<String, Object> preview =
                    wire(store.importFiles(List.of(fileWithIssue()), true, progress::add));
            assertTrue(snapshot == store.snapshot());
            assertEquals(
                    List.of("validating"),
                    progress.stream().map(ImportProgress::phase).distinct().toList());
            assertTrue((Boolean) preview.get("graphAnalysisPending"));
            assertFalse((Boolean) preview.get("graphRebuilt"));
            assertEquals("document_structure_and_semantics", preview.get("validationScope"));
            assertEquals(2, ((Map<?, ?>) preview.get("stats")).get("documents"));
            assertTrue(((Number) preview.get("issuesReturned")).intValue() > 0);

            progress.clear();
            Map<String, Object> unchanged = wire(store.importFiles(files, false, progress::add));
            assertTrue(snapshot == store.snapshot());
            assertFalse((Boolean) unchanged.get("graphRebuilt"));
            assertEquals(2L, progress.stream().filter(p -> p.message().contains("跳过")).count());
            assertEquals(
                    List.of("validating"),
                    progress.stream().map(ImportProgress::phase).distinct().toList());

            progress.clear();
            assertThrows(
                    com.icbc.val.common.exception.LineageDataValidationException.class,
                    () ->
                            wire(
                                    store.importFiles(
                                            List.of(files.get(0), files.get(0)),
                                            false,
                                            progress::add)));
            assertTrue(progress.stream().allMatch(p -> "validating".equals(p.phase())));
            assertEquals(2, store.snapshot().documents().size());
        }
    }

    @Test
    public void testValidationAndUnchangedImportsNeverAnalyzeSql() throws Exception {
        var analyses = new java.util.concurrent.atomic.AtomicInteger();
        LineageDocumentConverter adapter =
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator());
        try (LineageServiceImpl store =
                new LineageServiceImpl(
                        repository(temporary.newFile("no-rebuild.sqlite3").toPath()),
                        adapter,
                        relation -> {
                            analyses.incrementAndGet();
                            return true;
                        },
                        TableNameMapper.empty(),
                        NameDictionary.empty())) {
            List<ImportFile> files = List.of(file("one", "S.B::X", "S.A::X"));
            wire(store.importFiles(files, true));
            assertEquals(0, analyses.get());
            assertTrue(store.snapshot().documents().isEmpty());
            wire(store.importFiles(files, false));
            int afterImport = analyses.get();
            assertTrue(afterImport > 0);
            var snapshot = store.snapshot();
            wire(store.importFiles(files, false));
            wire(store.importFiles(files, true));
            assertEquals(afterImport, analyses.get());
            assertTrue(snapshot == store.snapshot());
            wire(store.importFiles(List.of(fileWithIssue()), false));
            var issues = store.snapshot().documents().get("east:review").issues();
            assertFalse(issues.isEmpty());
            assertTrue(issues.stream().allMatch(issue -> "east:review".equals(issue.document())));
        }
    }

    @Test
    public void testPersistsFallbackRelationsAndClearsReviewAfterAValidIncrementalUpdate()
            throws Exception {
        Path database = temporary.newFile("fallback.sqlite3").toPath();
        ImportFile invalidSql = file("fallback", "S.B::X", "S.A::X");
        String content =
                invalidSql
                        .content()
                        .replace(
                                "\"expression\":\"S.X\"",
                                "\"expression\":\"S.X\",\"sql_fragment\":\"SELECT ( FROM\"");
        ImportFile input = new ImportFile(BusinessLine.EAST, invalidSql.filename(), content);
        LineageServiceImpl store = store(repository(database));
        wire(store.importFiles(List.of(input), true));
        assertTrue(store.snapshot().documents().isEmpty());
        wire(store.importFiles(List.of(input), false));
        assertTrue(store.snapshot().raw().valueEdge("column:S.A::X", "column:S.B::X"));
        assertEquals(
                1L,
                store.snapshot().raw().issues().stream()
                        .filter(i -> "SQL_ANALYSIS_FALLBACK".equals(i.code()))
                        .count());
        store.close();

        LineageServiceImpl reopened = store(repository(database));
        assertTrue(reopened.snapshot().raw().valueEdge("column:S.A::X", "column:S.B::X"));
        Map<?, ?> evidence =
                (Map<?, ?>)
                        ((List<?>)
                                        reopened.snapshot()
                                                .mapped()
                                                .evidence("column:S.B::X", "", "", 0, 10, "")
                                                .get("items"))
                                .get(0);
        assertEquals("parse_failed", ((Map<?, ?>) evidence.get("sql_analysis")).get("reason"));
        assertEquals(
                1L,
                reopened.snapshot().mapped().issues().stream()
                        .filter(i -> "SQL_ANALYSIS_FALLBACK".equals(i.code()))
                        .count());
        String fixed = content.replace("SELECT ( FROM", "SELECT A.X AS X FROM S.A A");
        assertEquals(
                1,
                wire(reopened.importFiles(
                                List.of(
                                        new ImportFile(
                                                BusinessLine.EAST, invalidSql.filename(), fixed)),
                                false))
                        .get("updated"));
        assertFalse(
                reopened.snapshot().raw().issues().stream()
                        .anyMatch(i -> "SQL_ANALYSIS_FALLBACK".equals(i.code())));
        reopened.close();
    }

    @Test
    public void testDocumentSearchIncludesScriptNamesWithoutChangingFiltersOrPagination()
            throws Exception {
        try (LineageServiceImpl store =
                store(repository(temporary.newFile("script-search.sqlite3").toPath()))) {
            ImportFile first = file("one", "S.B::X", "S.A::X");
            ImportFile second = file("two", "S.C::X", "S.A::X");
            wire(
                    store.importFiles(
                            List.of(
                                    new ImportFile(
                                            BusinessLine.EAST,
                                            "alpha.json",
                                            first.content()
                                                    .replace(
                                                            "sample.sql",
                                                            "scripts/Balance-Only.SQL")),
                                    new ImportFile(
                                            BusinessLine.STANDARD,
                                            "beta.json",
                                            second.content()
                                                    .replace("sample.sql", "jobs/Other.sql"))),
                            false));
            var revision = store.snapshot().revision();
            Map<String, Object> found =
                    wire(store.documents("", "", "  scripts/balance-only.sql  ", 0, 1));
            assertEquals(1, page(found).get("totalNum"));
            assertEquals(2, found.get("allTotal"));
            assertEquals(
                    "east:one",
                    ((Map<?, ?>) ((List<?>) page(found).get("list")).get(0)).get("datasetId"));
            assertEquals(
                    1,
                    page(wire(store.documents("east", "", "BALANCE-ONLY.SQL", 0, 200)))
                            .get("totalNum"));
            assertEquals(
                    0,
                    page(wire(store.documents("standard", "", "BALANCE-ONLY.SQL", 0, 200)))
                            .get("totalNum"));
            assertEquals(
                    1,
                    page(wire(store.documents("standard", "", "other.sql", 0, 200)))
                            .get("totalNum"));
            assertEquals(
                    1, page(wire(store.documents("", "", "alpha.json", 0, 200))).get("totalNum"));
            assertEquals(
                    1, page(wire(store.documents("", "", "east:one", 0, 200))).get("totalNum"));
            Map<String, Object> pastEnd = wire(store.documents("", "", "balance-only.sql", 1, 200));
            assertEquals(1, page(pastEnd).get("totalNum"));
            assertTrue(((List<?>) page(pastEnd).get("list")).isEmpty());
            assertEquals(wire(revision), pastEnd.get("revision"));
            assertEquals(revision, store.snapshot().revision());
        }
    }

    private int catalogCount(SQLiteDataSource source) throws Exception {
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT count(*) FROM catalog_releases")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private Map<?, ?> page(Map<String, Object> result) {
        return (Map<?, ?>) result.get("page");
    }

    private LineageServiceImpl store(LineageRepository repository) {
        LineageDocumentConverter adapter =
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator());
        return new LineageServiceImpl(
                repository,
                adapter,
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty());
    }

    private LineageRepositoryImpl repository(Path database) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        return com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                dataSource, "sqlite", "");
    }

    private ImportFile file(String id, String target, String source) {
        String content =
                "{\"schema_version\":\"1.0\",\"dataset_id\":\""
                        + id
                        + "\",\"script_name\":\"sample.sql\",\"derivations\":[{\"target\":\""
                        + target
                        + "\",\"sources\":[{\"kind\":\"column\",\"ref\":\""
                        + source
                        + "\",\"path\":\"path\"}],\"transform_logic\":{\"path\":{\"expression\":\"S.X\"}}}]}";
        return new ImportFile(BusinessLine.EAST, id + ".json", content);
    }

    private ImportFile fileWithIssue() {
        String content =
                "{\"schema_version\":\"1.0\",\"dataset_id\":\"review\","
                        + "\"script_name\":\"review.sql\",\"derivations\":[{\"target\":\"S.D::X\","
                        + "\"sources\":[],\"transform_logic\":{\"path\":{\"expression\":\"1\"}}}]}";
        return new ImportFile(BusinessLine.EAST, "review.json", content);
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
