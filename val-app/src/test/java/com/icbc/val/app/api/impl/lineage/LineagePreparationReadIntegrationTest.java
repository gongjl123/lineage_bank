package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;

public class LineagePreparationReadIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private LineageServiceImpl store;
    private SQLiteDataSource source;
    private ImportFile first;

    @Before
    public void setup() throws Exception {
        var path = temporary.newFile().toPath();
        store = ImportConflictIntegrationTest.store(path);
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + path.toAbsolutePath());
        first = ImportConflictIntegrationTest.file("old/job_%!.json", "S.A::C", "S.OUT::C", null);
        store.importFiles(List.of(first), false);
        var second =
                new ImportFile(
                        BusinessLine.EAST,
                        "other/JOB_%!.JSON",
                        first.content()
                                .replace("job.sql", "other.sql")
                                .replace("S.A::C", "S.B::C"));
        var blocked = new ImportFile(BusinessLine.STD, "blocked/job_%!.json", first.content());
        store.importFiles(List.of(second, blocked), false);
    }

    @After
    public void close() {
        store.close();
    }

    private void set(String field, Object value) throws Exception {
        var f = LineageServiceImpl.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(store, value);
    }

    private void enable(boolean metadataOnly) throws Exception {
        QueryProjectionFixture.prepare(source, store);
        set(
                "readRepository",
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30)));
        set("detailReadEnabled", true);
        if (metadataOnly) {
            var current = store.snapshot();
            set(
                    "snapshot",
                    new LineageSnapshot(
                            null,
                            null,
                            Map.of(),
                            current.catalog(),
                            current.catalogVersion(),
                            current.revision()));
        }
    }

    private JsonNode stable(Object value) {
        JsonNode node = json.valueToTree(value);
        stripVolatile(node);
        return node;
    }

    private void stripVolatile(JsonNode node) {
        if (node.isObject()) {
            ((ObjectNode) node).remove("elapsedMillis");
            ((ObjectNode) node).remove("updated_at");
        }
        node.elements().forEachRemaining(this::stripVolatile);
    }

    @Test
    public void testImportChoicesAndMovedLegacyFilesMatchWithoutResidentDocuments()
            throws Exception {
        var original = store.snapshot().documents().get("east:legacy:old/job_%!.json");
        var changed =
                ImportConflictIntegrationTest.file("new/JOB_%!.JSON", "S.NEW::C", "S.OUT::C", null);
        var formatted =
                new ImportFile(
                        BusinessLine.EAST,
                        "moved/JOB_%!.JSON",
                        json.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(json.readTree(first.content())),
                        null,
                        null,
                        new ImportDecision("review", null, null, null));
        var legacy = new ImportFile(BusinessLine.EAST, "moved/JOB_%!.JSON", changed.content());
        var newOne =
                ImportConflictIntegrationTest.file("fresh/batch.json", "S.C::C", "S.ONE::C", null);
        var newTwo =
                ImportConflictIntegrationTest.file("again/batch.json", "S.D::C", "S.TWO::C", null);
        var cases =
                List.of(
                        List.of(changed),
                        List.of(formatted),
                        List.of(legacy),
                        List.of(ImportConflictIntegrationTest.choice(changed, "skip", null)),
                        List.of(ImportConflictIntegrationTest.choice(changed, "add", null)),
                        List.of(ImportConflictIntegrationTest.choice(changed, "update", original)),
                        List.of(newOne, newTwo),
                        List.of(ImportConflictIntegrationTest.choice(newOne, "add", null), newTwo));
        var expected = new ArrayList<JsonNode>();
        for (var files : cases) {
            expected.add(stable(store.importFiles(files, true)));
        }
        var invalid =
                List.of(
                        List.of(
                                new ImportFile(
                                        BusinessLine.EAST,
                                        "bad.json",
                                        changed.content(),
                                        null,
                                        null,
                                        new ImportDecision(
                                                "update",
                                                null,
                                                "hash",
                                                com.icbc.val.domain.model.lineage.util
                                                        .LineageDigestUtils.sha256(
                                                        changed.content())))),
                        List.of(
                                ImportConflictIntegrationTest.choice(first, "update", original),
                                ImportConflictIntegrationTest.choice(changed, "update", original)),
                        List.of(
                                legacy,
                                new ImportFile(
                                        BusinessLine.EAST,
                                        "again/JOB_%!.JSON",
                                        changed.content())));
        var errors = new ArrayList<JsonNode>();
        for (var files : invalid) {
            errors.add(
                    stable(
                            assertThrows(
                                            LineageDataValidationException.class,
                                            () -> store.importFiles(files, true))
                                    .getIssues()));
        }
        enable(true);
        var snapshot = store.snapshot();
        for (int i = 0; i < cases.size(); i++) {
            assertEquals(
                    "case " + i, expected.get(i), stable(store.importFiles(cases.get(i), true)));
        }
        for (int i = 0; i < invalid.size(); i++) {
            var files = invalid.get(i);
            assertEquals(
                    errors.get(i),
                    stable(
                            assertThrows(
                                            LineageDataValidationException.class,
                                            () -> store.importFiles(files, true))
                                    .getIssues()));
        }
        assertSame(snapshot, store.snapshot());
        assertEquals(snapshot.revision(), store.repository().revision());
    }

    @Test
    public void testReassignmentAndCatalogTokensMatchIncludingConflictsStaleAndMissingSelections()
            throws Exception {
        var original = store.snapshot().documents().get("east:legacy:old/job_%!.json");
        var selected = List.of(new LineageDocumentSelectionParam(original.id(), original.hash()));
        var mixed =
                List.of(
                        selected.get(0),
                        new LineageDocumentSelectionParam("east:legacy:other/JOB_%!.JSON", "stale"),
                        new LineageDocumentSelectionParam("missing", "hash"));
        var expected = new ArrayList<JsonNode>();
        for (var selection : List.of(selected, mixed)) {
            for (var target : List.of(BusinessLine.EAST, BusinessLine.STD, BusinessLine.YBT)) {
                expected.add(stable(store.previewReassignment(selection, target)));
            }
        }
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.OUT", "target", "S.LAKE")));
        var catalog = stable(store.previewCatalog(patch));
        enable(true);
        int n = 0;
        for (var selection : List.of(selected, mixed)) {
            for (var target : List.of(BusinessLine.EAST, BusinessLine.STD, BusinessLine.YBT)) {
                assertEquals(
                        expected.get(n++), stable(store.previewReassignment(selection, target)));
            }
        }
        assertEquals(catalog, stable(store.previewCatalog(patch)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        store.previewReassignment(
                                List.of(selected.get(0), selected.get(0)), BusinessLine.YBT));
    }

    @Test
    public void testPreparedTokensWorkWithPublicationAndBecomeStaleAfterAnotherImport()
            throws Exception {
        var original = store.snapshot().documents().get("east:legacy:old/job_%!.json");
        var selected = List.of(new LineageDocumentSelectionParam(original.id(), original.hash()));
        String oldToken = store.previewReassignment(selected, BusinessLine.YBT).previewToken();
        enable(false);
        var added =
                ImportConflictIntegrationTest.file("new/added.json", "S.X::C", "S.ADDED::C", null);
        store.importFiles(List.of(added), false);
        var current = store.snapshot();
        assertThrows(
                IllegalArgumentException.class,
                () -> store.reassign(selected, BusinessLine.YBT, oldToken));
        assertSame(current, store.snapshot());
        var preview = store.previewReassignment(selected, BusinessLine.YBT);
        assertTrue(preview.canApply());
        store.reassign(selected, BusinessLine.YBT, preview.previewToken());
        assertTrue(store.snapshot().documents().containsKey("ybt:legacy:old/job_%!.json"));
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.OUT", "target", "S.LAKE")));
        var catalog = store.previewCatalog(patch);
        assertTrue(store.publishCatalog(patch, catalog.previewToken()).changed());
        var reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var query = new LineageQueryServiceImpl(store, reads, true, true, true, true);
        assertEquals(
                store.snapshot().documents().size(), query.stats("mapped").documents().intValue());
    }

    @Test
    public void testBatchReassignmentUsesPreparationBudgetAndRetainsConflicts() throws Exception {
        var selected = store.snapshot().documents().values().stream()
                .map(document -> new LineageDocumentSelectionParam(document.id(), document.hash()))
                .toList();
        var expected = store.previewReassignment(selected, BusinessLine.STD);
        assertTrue(expected.conflicts().intValue() > 0);
        assertTrue(expected.unchanged().intValue() > 0);
        enable(true);
        set("readRepository", new LineageReadRepositoryImpl(source, LineageLocalMyBatis.sessions(source),
                new DataSourceTransactionManager(source), "sqlite", "", "", new LineageReadLimitsDO(2, 65536, 30)));
        assertEquals(stable(expected), stable(store.previewReassignment(selected, BusinessLine.STD)));
        assertThrows(com.icbc.val.domain.model.lineage.exception.LineageReadLimitException.class,
                () -> store.documents("", "", "", 0, 10));
    }

    @Test
    public void testScopedPreparationsRespectApplicationAndInferredSchema() throws Exception {
        var metadata =
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                new DqcTable("a", "APP", "S", "OUT", "目标", "1", "Y"),
                                new DqcTable("b", "OTHER", "S", "OUT", "目标", "1", "Y")),
                        List.of());
        set("dqcRepository", (DqcMetadataRepository) () -> metadata);
        store.publishMetadata(store.previewMetadata().previewToken());
        var scope = store.resolveImportScope("APP", "S", store.metadata().version());
        var incoming = new ImportFile(scope, "scoped.json", first.content(), null);
        store.importFiles(List.of(incoming), false);
        var row =
                store.snapshot().documents().values().stream()
                        .filter(d -> d.line().equals(scope.key()))
                        .findFirst()
                        .orElseThrow();
        var selected = List.of(new LineageDocumentSelectionParam(row.id(), row.hash()));
        var other = store.resolveImportScope("OTHER", null, store.metadata().version());
        var expected = stable(store.previewScopedReassignment(selected, other));
        var unchanged = stable(store.previewScopedReassignment(selected, scope));
        var validation = stable(store.importFiles(List.of(incoming), true));
        enable(true);
        assertEquals(expected, stable(store.previewScopedReassignment(selected, other)));
        assertEquals(unchanged, stable(store.previewScopedReassignment(selected, scope)));
        assertEquals(validation, stable(store.importFiles(List.of(incoming), true)));
    }

    @Test
    public void testDurableAsyncValidationRunsWithoutResidentGraphsAndKeepsItsResult()
            throws Exception {
        enable(true);
        var snapshot = store.snapshot();
        var directory = temporary.newFolder().toString();
        String id;
        try (var jobs = new LineageImportJobServiceImpl(store)) {
            id =
                    jobs.submit(
                            List.of(
                                    ImportConflictIntegrationTest.file(
                                            "moved/JOB_%!.JSON", "S.NEW::C", "S.OUT::C", null)),
                            true);
            com.icbc.val.api.lineage.dto.LineageJobStatusDTO result = null;
            for (int attempt = 0; attempt < 300; attempt++) {
                result = jobs.get(id);
                if (List.of("succeeded", "failed").contains(result.status())) {
                    break;
                }
                Thread.sleep(20);
            }
            assertNotNull(result);
            assertEquals(result.error(), "succeeded", result.status());
            assertEquals("IMPORT_NAME_CONFLICT", result.result().issues().get(0).code());
            assertEquals(Long.valueOf(1), result.result().inputCount());
        }
        try (var restored = new LineageImportJobServiceImpl(store)) {
            assertEquals("succeeded", restored.get(id).status());
            assertEquals("IMPORT_NAME_CONFLICT", restored.get(id).result().issues().get(0).code());
        }
        set(
                "readRepository",
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 1, 30)));
        try (var jobs = new LineageImportJobServiceImpl(store)) {
            String rejected =
                    jobs.submit(
                            List.of(
                                    ImportConflictIntegrationTest.file(
                                            "moved/JOB_%!.JSON", "S.NEW::C", "S.OUT::C", null)),
                            true);
            com.icbc.val.api.lineage.dto.LineageJobStatusDTO result = null;
            for (int attempt = 0; attempt < 300; attempt++) {
                result = jobs.get(rejected);
                if (List.of("succeeded", "failed").contains(result.status())) {
                    break;
                }
                Thread.sleep(20);
            }
            assertNotNull(result);
            assertEquals("failed", result.status());
            assertTrue(result.error(), result.error().contains("超过读取上限"));
        }
        var changed = new com.icbc.val.domain.model.lineage.exception.LineageReadVersionException();
        assertEquals(changed.getMessage(), LineageImportJobServiceImpl.publicFailure(changed));
        var projection =
                new com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException();
        assertEquals(
                projection.getMessage(), LineageImportJobServiceImpl.publicFailure(projection));
        assertSame(snapshot, store.snapshot());
        assertEquals(snapshot.revision(), store.repository().revision());
    }
}
