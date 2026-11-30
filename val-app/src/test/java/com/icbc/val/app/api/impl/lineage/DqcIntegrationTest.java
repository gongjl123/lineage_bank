package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.api.lineage.param.LineageUploadFileParam;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class DqcIntegrationTest {
    @Test
    public void testApplicationsCanImportBeforeNameRefreshAndReadsOncePerBatchScope()
            throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            assertTrue(store.applications().isEmpty());
            var choices = new AtomicReference<>(List.of("APP"));
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            dqc(
                    store,
                    new DqcMetadataRepository() {
                        @Override
                        public DqcMetadataCatalog load() {
                            throw new AssertionError("Application lookup must not load names");
                        }

                        @Override
                        public List<String> applications() {
                            reads.incrementAndGet();
                            return choices.get();
                        }
                    });
            long version = store.metadata().version();
            assertTrue(store.metadata().applications().isEmpty());
            assertEquals(List.of("APP"), store.applications());
            var scope = store.resolveImportScope("APP", null, version);
            reads.set(0);
            assertEquals(
                    Long.valueOf(2),
                    store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    scope,
                                                    "first.json",
                                                    document("first", "S.T::ID"),
                                                    null),
                                            new ImportFile(
                                                    scope,
                                                    "second.json",
                                                    document("second", "S.B::ID"),
                                                    null)),
                                    false)
                            .added());
            assertEquals(1, reads.get());
            assertEquals(version, store.metadata().version());
            choices.set(List.of("NEW"));
            assertEquals(List.of("NEW"), store.applications());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.resolveImportScope("APP", null, version));
            assertEquals("NEW", store.resolveImportScope("NEW", null, version).application());
        }
    }

    @Test
    public void testApplicationImportScopeRequiresCurrentCatalog() throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            dqc(store, () -> catalog("编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var scope = store.resolveImportScope("APP", null, version);
            assertEquals("APP", scope.application());
            assertEquals("", scope.schema());
            assertThrows(
                    IllegalStateException.class,
                    () -> store.resolveImportScope("APP", null, version - 1));
            assertTrue(store.snapshot().documents().isEmpty());
        }
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testImportsLegacyAndStandardFieldTokensWithoutExpandingWildcardSources()
            throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            dqc(store, () -> catalog("真实字段"));
            store.publishMetadata(store.previewMetadata().previewToken());
            var scope = store.resolveImportScope("APP", null, store.metadata().version());
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var standard =
                    (com.fasterxml.jackson.databind.node.ObjectNode)
                            json.readTree(document("tokens", "S.RESULT::TOTAL"));
            var sources =
                    (com.fasterxml.jackson.databind.node.ArrayNode)
                            standard.get("derivations").get(0).get("sources");
            sources.removeAll();
            var refs = List.of("S.T::*", "S.T::1", "S.T::COUNT(1)");
            for (String ref : refs) {
                sources.addObject().put("kind", "column").put("ref", ref).put("path", "p");
            }
            var legacy = standard.deepCopy();
            legacy.remove(List.of("schema_version", "dataset_id"));
            var legacySources =
                    (com.fasterxml.jackson.databind.node.ArrayNode)
                            legacy.get("derivations").get(0).get("sources");
            legacySources.removeAll();
            for (String ref : refs) {
                legacySources.add("<p>" + ref);
            }
            var files =
                    List.of(
                            new ImportFile(scope, "standard.json", standard.toString(), null),
                            new ImportFile(scope, "legacy.json", legacy.toString(), null));
            assertEquals(Long.valueOf(2), store.importFiles(files, true).added());
            assertTrue(store.snapshot().documents().isEmpty());
            assertEquals(Long.valueOf(2), store.importFiles(files, false).added());
            for (var saved : store.snapshot().documents().values()) {
                assertEquals(
                        refs,
                        saved.normalized().derivations().get(0).sources().stream()
                                .map(s -> s.ref())
                                .toList());
            }
            var actualScope = new ImportScope("APP", "S", scope.catalogVersion());
            assertEquals(
                    standard,
                    store.snapshot().documents().get(actualScope.key() + ":tokens").original());
            assertEquals(
                    legacy,
                    store.snapshot()
                            .documents()
                            .get(actualScope.key() + ":legacy:legacy.json")
                            .original());
            var query = new LineageQueryServiceImpl(store);
            for (String view : List.of("raw", "mapped")) {
                for (String ref : refs) {
                    var node = query.node(id("APP", ref), view);
                    assertEquals(ref, node.qualifiedName());
                    assertEquals("unmatched", node.nameStatus());
                    assertEquals("", node.chineseName());
                }
                assertEquals(
                        0L,
                        query.nodes(
                                        new LineageNodeFilterDO("S.T::ID", "column", "", "all", ""),
                                        0,
                                        20,
                                        "",
                                        "",
                                        view)
                                .getTotalNum());
            }
            assertEquals(Long.valueOf(2), store.importFiles(files, false).unchanged());
        }
    }

    @Test
    public void testImportsSchemasAbsentFromDqcAndRefreshesNamesWithoutChangingLineage()
            throws Exception {
        var source = source();
        var metadata =
                new AtomicReference<>(
                        new DqcMetadataCatalog(
                                true,
                                List.of(
                                        new DqcTable("1", "APP", "S", "T", "已有表", "1", "Y"),
                                        new DqcTable(
                                                "2", "OTHER", "NEW_DATA", "T", "其他应用表", "1", "Y")),
                                List.of(new DqcColumn("2", "2", "ID", "其他应用编号", "1"))));
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            dqc(store, metadata::get);
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var automatic = store.resolveImportScope("APP", null, version);
            var explicit = store.resolveImportScope("APP", "NEW_DATA", version);
            var file =
                    new ImportFile(automatic, "new.json", document("new", "NEW_DATA.T::ID"), null);
            assertEquals(Long.valueOf(1), store.importFiles(List.of(file), true).changed());
            assertTrue(store.snapshot().documents().isEmpty());
            assertEquals(Long.valueOf(1), store.importFiles(List.of(file), false).changed());
            assertEquals(
                    "NEW_DATA",
                    store.snapshot()
                            .documents()
                            .get(explicit.key() + ":new")
                            .normalized()
                            .metadata()
                            .get("import_schema"));
            assertEquals(
                    Long.valueOf(1),
                    store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    explicit,
                                                    file.filename(),
                                                    file.content(),
                                                    null)),
                                    false)
                            .unchanged());
            var query = new LineageQueryServiceImpl(store);
            for (String view : List.of("raw", "mapped")) {
                var node = query.node(id("APP", "NEW_DATA.T::ID"), view);
                assertEquals("NEW_DATA.T::ID", node.qualifiedName());
                assertEquals("unmatched", node.nameStatus());
                assertEquals("", node.chineseName());
                assertEquals("unmatched", query.node(id("APP", "X.INPUT::ID"), view).nameStatus());
            }
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.resolveImportScope("UNKNOWN", "NEW_DATA", version));
            assertThrows(
                    IllegalStateException.class,
                    () -> store.resolveImportScope("APP", "NEW_DATA", version - 1));
            var before = store.snapshot();
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    explicit,
                                                    "mismatch.json",
                                                    document("mismatch", "S.T::ID"),
                                                    null)),
                                    false));
            assertSame(before, store.snapshot());
            metadata.set(
                    new DqcMetadataCatalog(
                            true,
                            List.of(
                                    new DqcTable("1", "APP", "S", "T", "已有表", "1", "Y"),
                                    new DqcTable("2", "OTHER", "NEW_DATA", "T", "其他应用表", "1", "Y"),
                                    new DqcTable("3", "APP", "NEW_DATA", "T", "补录表", "1", "Y")),
                            List.of(
                                    new DqcColumn("2", "2", "ID", "其他应用编号", "1"),
                                    new DqcColumn("3", "3", "ID", "补录编号", "1"))));
            store.publishMetadata(store.previewMetadata().previewToken());
            assertSame(before.raw(), store.snapshot().raw());
            assertSame(
                    before.mapped().projectedGraph(), store.snapshot().mapped().projectedGraph());
            assertEquals("补录编号", query.node(id("APP", "NEW_DATA.T::ID"), "raw").chineseName());
        }
        try (var reopened =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            assertEquals(1, reopened.snapshot().documents().size());
            assertEquals(
                    "补录编号",
                    new LineageQueryServiceImpl(reopened)
                            .node(id("APP", "NEW_DATA.T::ID"), "mapped")
                            .chineseName());
        }
    }

    @Test
    public void testInfersEachFilesSchemaAndReusesExistingScopedIdentitiesAtomically()
            throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var automatic = store.resolveImportScope("APP", null, version);
            assertEquals("", automatic.schema());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.resolveImportScope("UNKNOWN", null, version));
            var explicit = store.resolveImportScope("APP", "S", version);
            store.importFiles(
                    List.of(new ImportFile(explicit, "s.json", document("same", "S.T::ID"), null)),
                    false);
            var files =
                    List.of(
                            new ImportFile(automatic, "s.json", document("same", "S.T::ID"), null),
                            new ImportFile(automatic, "q.json", document("same", "Q.T::ID"), null));
            var validation = store.importFiles(files, true);
            assertEquals(Long.valueOf(1), validation.unchanged());
            assertEquals(Long.valueOf(1), validation.changed());
            assertEquals(1, store.snapshot().documents().size());
            store.importFiles(files, false);
            assertEquals(2, store.snapshot().documents().size());
            assertTrue(store.snapshot().documents().containsKey(explicit.key() + ":same"));
            var q = new ImportScope("APP", "Q", version);
            assertEquals(
                    "Q",
                    store.snapshot()
                            .documents()
                            .get(q.key() + ":same")
                            .normalized()
                            .metadata()
                            .get("import_schema"));
            assertEquals(Long.valueOf(2), store.importFiles(files, false).unchanged());
            var before = store.snapshot();
            var valid = new ImportFile(automatic, "new.json", document("new", "S.T::ID"), null);
            var invalid =
                    new ImportFile(
                            new ImportScope("UNKNOWN", "S", version),
                            "unknown.json",
                            document("unknown", "S.T::ID"),
                            null);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.importFiles(List.of(valid, invalid), false));
            assertSame(before, store.snapshot());
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var mixed = json.readTree(document("mixed", "S.T::ID"));
            ((com.fasterxml.jackson.databind.node.ArrayNode) mixed.get("derivations"))
                    .add(json.readTree(document("mixed", "Q.T::ID")).get("derivations").get(0));
            assertEquals(
                    Long.valueOf(1),
                    store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    automatic,
                                                    "mixed.json",
                                                    mixed.toString(),
                                                    null)),
                                    true)
                            .added());
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    explicit,
                                                    "mixed.json",
                                                    mixed.toString(),
                                                    null)),
                                    true));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.previewScopedReassignment(List.of(), automatic));
            assertSame(before, store.snapshot());
        }
    }

    @Test
    public void testImportsMultiSchemaDocumentsIntactInSnapshotAndOnDemandModes() throws Exception {
        for (String mode : List.of("snapshot", "on-demand")) {
            var source = source();
            var repository =
                    com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                            source, "sqlite", "");
            var seed = store(repository);
            LineageServiceImpl active = seed;
            com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl reads =
                    null;
            if ("on-demand".equals(mode)) {
                QueryProjectionFixture.prepare(source, seed);
                reads =
                        new com.icbc.val.infrastructure.lineage.repository.impl
                                .LineageReadRepositoryImpl(
                                source,
                                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis
                                        .sessions(source),
                                new org.springframework.jdbc.datasource
                                        .DataSourceTransactionManager(source),
                                "sqlite",
                                "",
                                "",
                                new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
                active =
                        new LineageServiceImpl(
                                repository,
                                new LineageDocumentConverter(
                                        new LineageJsonParser(),
                                        new LineageSchemaValidator(),
                                        new LineageSemanticValidator()),
                                new DruidValueLineageDecider(),
                                TableNameMapper.empty(),
                                NameDictionary.empty(),
                                mode,
                                reads,
                                com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO
                                        .defaults());
            }
            try (var store = active) {
                dqc(
                        store,
                        () ->
                                new DqcMetadataCatalog(
                                        true,
                                        List.of(
                                                new DqcTable(
                                                        "1",
                                                        "FSIS",
                                                        "BDSP_EDW2",
                                                        "T",
                                                        "仓库表",
                                                        "1",
                                                        "Y"),
                                                new DqcTable(
                                                        "2",
                                                        "FSIS",
                                                        "BDSP_GCMSINCF",
                                                        "T",
                                                        "业务表",
                                                        "1",
                                                        "Y")),
                                        List.of(
                                                new DqcColumn("1", "1", "ID", "仓库编号", "1"),
                                                new DqcColumn("2", "2", "ID", "业务编号", "1"))));
                store.publishMetadata(store.previewMetadata().previewToken());
                var scope = store.resolveImportScope("FSIS", null, store.metadata().version());
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                var original = json.readTree(document("mixed", "BDSP_EDW2.T::ID"));
                ((com.fasterxml.jackson.databind.node.ArrayNode) original.get("derivations"))
                        .add(
                                json.readTree(document("mixed", "BDSP_GCMSINCF.T::ID"))
                                        .get("derivations")
                                        .get(0));
                var file = new ImportFile(scope, "mixed.json", original.toString(), null);
                var revision = repository.revision();
                assertEquals(Long.valueOf(1), store.importFiles(List.of(file), true).added());
                assertEquals(revision, repository.revision());
                assertEquals(Long.valueOf(1), store.importFiles(List.of(file), false).added());
                var saved = repository.loadDocuments().get(0);
                assertEquals(scope.key() + ":mixed", saved.id());
                assertEquals(original, saved.original());
                assertEquals("FSIS", saved.normalized().metadata().get("application"));
                assertEquals("", saved.normalized().metadata().get("import_schema"));
                assertEquals(
                        List.of("BDSP_EDW2", "BDSP_GCMSINCF"),
                        saved.normalized().metadata().get("import_schemas"));
                assertEquals(
                        List.of("BDSP_EDW2.T::ID", "BDSP_GCMSINCF.T::ID"),
                        saved.normalized().derivations().stream()
                                .map(item -> item.target())
                                .toList());
                var queries =
                        new LineageQueryServiceImpl(store, reads, false, false, false, false, mode);
                for (String view : List.of("raw", "mapped")) {
                    assertEquals(
                            "仓库编号",
                            queries.node(id("FSIS", "BDSP_EDW2.T::ID"), view).chineseName());
                    assertEquals(
                            "业务编号",
                            queries.node(id("FSIS", "BDSP_GCMSINCF.T::ID"), view).chineseName());
                }
                assertTrue(
                        queries.lines("mapped").items().stream()
                                .anyMatch(row -> "FSIS / 多 schema".equals(row.name())));
                assertEquals(Long.valueOf(1), store.importFiles(List.of(file), false).unchanged());
                assertEquals(1L, store.documents("", "FSIS", "mixed", 0, 20).page().getTotalNum());
                var explicit = new ImportScope("FSIS", "BDSP_EDW2", scope.catalogVersion());
                var committed = repository.revision();
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                store.importFiles(
                                        List.of(
                                                new ImportFile(
                                                        explicit,
                                                        file.filename(),
                                                        file.content(),
                                                        null)),
                                        false));
                assertEquals(committed, repository.revision());
                assertEquals(1, repository.loadDocuments().size());
                if ("on-demand".equals(mode)) {
                    assertTrue(store.snapshot().documents().isEmpty());
                    assertNull(store.snapshot().raw());
                    assertNull(store.snapshot().mapped());
                }
            }
            try (var reopened =
                    store(
                            com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                    source, "sqlite", ""))) {
                var saved = reopened.snapshot().documents().values().iterator().next();
                assertEquals(
                        List.of("BDSP_EDW2", "BDSP_GCMSINCF"),
                        saved.normalized().metadata().get("import_schemas"));
                assertEquals(2, saved.normalized().derivations().size());
                assertEquals(
                        "业务编号",
                        new LineageQueryServiceImpl(reopened)
                                .node(id("FSIS", "BDSP_GCMSINCF.T::ID"), "raw")
                                .chineseName());
            }
        }
    }

    @Test
    public void testFiltersDocumentsByApplicationAcrossSchemasWithSearchAndPaging()
            throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var app = store.resolveImportScope("APP", null, version);
            var other = store.resolveImportScope("OTHER", null, version);
            store.importFiles(
                    List.of(
                            new ImportFile(app, "common-s.json", document("same", "S.T::ID"), null),
                            new ImportFile(app, "common-q.json", document("same", "Q.T::ID"), null),
                            new ImportFile(
                                    other, "common-other.json", document("same", "S.T::ID"), null)),
                    false);
            var all = store.documents("", "APP", "common", 0, 20);
            assertEquals(2L, all.page().getTotalNum());
            assertEquals(Long.valueOf(3), all.allTotal());
            assertEquals(
                    Set.of("S", "Q"),
                    all.page().getList().stream()
                            .map(item -> item.schema())
                            .collect(java.util.stream.Collectors.toSet()));
            assertTrue(
                    all.page().getList().stream()
                            .allMatch(item -> "APP".equals(item.application())));
            var first = store.documents("", "APP", "common", 0, 1);
            var second = store.documents("", "APP", "common", 1, 1);
            assertEquals(2L, first.page().getTotalNum());
            assertEquals(1, first.page().getList().size());
            assertNotEquals(
                    first.page().getList().get(0).datasetId(),
                    second.page().getList().get(0).datasetId());
            assertEquals(1L, store.documents("", "APP", "common-q", 0, 20).page().getTotalNum());
            assertEquals(1L, store.documents("", "OTHER", "", 0, 20).page().getTotalNum());
            assertEquals(0L, store.documents("", "UNKNOWN", "", 0, 20).page().getTotalNum());
            assertEquals(
                    1L,
                    store.documents(new ImportScope("APP", "S", version).key(), "APP", "", 0, 20)
                            .page()
                            .getTotalNum());
            assertEquals(
                    0L,
                    store.documents(new ImportScope("APP", "S", version).key(), "OTHER", "", 0, 20)
                            .page()
                            .getTotalNum());
            assertEquals(3L, store.documents("", "", "", 0, 20).page().getTotalNum());
        }
    }

    @Test
    public void testReassignsApplicationAcrossSchemasThroughJobsAndRestart() throws Exception {
        var source = source();
        var originals = new HashMap<String, com.fasterxml.jackson.databind.JsonNode>();
        try (var store =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                var jobs = new LineageImportJobServiceImpl(store)) {
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var app = store.resolveImportScope("APP", null, version);
            var other = store.resolveImportScope("OTHER", null, version);
            var files =
                    List.of(
                            new ImportFile(app, "s.json", document("same", "S.T::ID"), null),
                            new ImportFile(app, "q.json", document("same", "Q.T::ID"), null));
            store.importFiles(files, false);
            var selected =
                    store.snapshot().documents().values().stream()
                            .map(
                                    item -> {
                                        originals.put(
                                                (String)
                                                        item.normalized()
                                                                .metadata()
                                                                .get("import_schema"),
                                                item.original());
                                        return new LineageDocumentSelectionParam(
                                                item.id(), item.hash());
                                    })
                            .toList();
            var preview = store.previewScopedReassignment(selected, other);
            assertTrue(preview.canApply());
            assertEquals(Long.valueOf(2), preview.changed());
            assertEquals(
                    Set.of(
                            new ImportScope("OTHER", "S", version).key(),
                            new ImportScope("OTHER", "Q", version).key()),
                    preview.items().stream()
                            .map(item -> item.toLine())
                            .collect(java.util.stream.Collectors.toSet()));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.validateScopedReassignment(selected, other, "bad"));
            await(jobs, jobs.submitScopedReassignment(selected, other, preview.previewToken()));
            assertEquals(2, store.snapshot().documents().size());
            var moved =
                    store.snapshot().documents().values().stream()
                            .map(
                                    item -> {
                                        String schema =
                                                (String)
                                                        item.normalized()
                                                                .metadata()
                                                                .get("import_schema");
                                        assertEquals(
                                                "OTHER",
                                                item.normalized().metadata().get("application"));
                                        assertEquals(
                                                new ImportScope("OTHER", schema, version).key()
                                                        + ":same",
                                                item.id());
                                        assertEquals(originals.get(schema), item.original());
                                        assertEquals(
                                                schema + ".T::ID",
                                                item.normalized().derivations().get(0).target());
                                        return new LineageDocumentSelectionParam(
                                                item.id(), item.hash());
                                    })
                            .toList();
            var unchanged = store.previewScopedReassignment(moved, other);
            assertEquals(Long.valueOf(2), unchanged.unchanged());
            assertFalse(unchanged.canApply());
            assertEquals(
                    Long.valueOf(2),
                    store.importFiles(
                                    files.stream()
                                            .map(
                                                    file ->
                                                            new ImportFile(
                                                                    other,
                                                                    file.filename(),
                                                                    file.content(),
                                                                    null))
                                            .toList(),
                                    false)
                            .unchanged());
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            store.previewScopedReassignment(
                                    moved, new ImportScope("OTHER", "", version - 1)));
        }
        try (var reopened =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            assertEquals(2, reopened.snapshot().documents().size());
            for (var item : reopened.snapshot().documents().values()) {
                String schema = (String) item.normalized().metadata().get("import_schema");
                assertEquals("OTHER", item.normalized().metadata().get("application"));
                assertEquals(originals.get(schema), item.original());
                assertEquals(
                        "OTHER",
                        new LineageQueryServiceImpl(reopened)
                                .node(id("OTHER", schema + ".T::ID"), "raw")
                                .application());
            }
        }
    }

    @Test
    public void testReassignsRegisteredMultiSchemaDocumentWithoutChangingTargets() throws Exception {
        try (var store = store(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source(), "sqlite", ""))) {
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var from = store.resolveImportScope("APP", null, version);
            var to = store.resolveImportScope("OTHER", null, version);
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var mixed = json.readTree(document("mixed", "S.T::ID"));
            ((com.fasterxml.jackson.databind.node.ArrayNode) mixed.get("derivations"))
                    .add(json.readTree(document("mixed", "Q.T::ID")).get("derivations").get(0));
            store.importFiles(List.of(new ImportFile(from, "mixed.json", mixed.toString(), null)), false);
            var original = store.snapshot().documents().get(from.key() + ":mixed");
            var selected = List.of(new LineageDocumentSelectionParam(original.id(), original.hash()));
            var review = store.previewScopedReassignment(selected, to);
            assertTrue(review.canApply());
            assertEquals(Long.valueOf(1), store.reassignScoped(selected, to, review.previewToken()).changed());
            var moved = store.snapshot().documents().get(to.key() + ":mixed");
            assertEquals(original.original(), moved.original());
            assertEquals(original.normalized().derivations(), moved.normalized().derivations());
            assertEquals("OTHER", moved.normalized().metadata().get("application"));
            assertEquals("", moved.normalized().metadata().get("import_schema"));
            assertEquals(List.of("Q", "S"), moved.normalized().metadata().get("import_schemas"));
        }
    }

    @Test
    public void testApplicationReassignmentRejectsOccupiedTargetsAndAmbiguousSchemasAtomically()
            throws Exception {
        try (var store =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source(), "sqlite", ""));
                var jobs = new LineageImportJobServiceImpl(store)) {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var mixed = json.readTree(document("mixed", "S.T::ID"));
            ((com.fasterxml.jackson.databind.node.ArrayNode) mixed.get("derivations"))
                    .add(json.readTree(document("mixed", "Q.T::ID")).get("derivations").get(0));
            store.importFiles(
                    List.of(new ImportFile(BusinessLine.EAST, "mixed.json", mixed.toString())),
                    false);
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            long version = store.metadata().version();
            var app = store.resolveImportScope("APP", null, version);
            var other = store.resolveImportScope("OTHER", null, version);
            store.importFiles(
                    List.of(
                            new ImportFile(app, "s.json", document("same", "S.T::ID"), null),
                            new ImportFile(app, "q.json", document("same", "Q.T::ID"), null),
                            new ImportFile(
                                    other, "occupied.json", document("same", "Q.T::ID"), null)),
                    false);
            var before = store.snapshot();
            var selected =
                    before.documents().values().stream()
                            .filter(
                                    item ->
                                            "APP"
                                                    .equals(
                                                            item.normalized()
                                                                    .metadata()
                                                                    .get("application")))
                            .map(item -> new LineageDocumentSelectionParam(item.id(), item.hash()))
                            .toList();
            var conflict = store.previewScopedReassignment(selected, other);
            assertEquals(Long.valueOf(1), conflict.changed());
            assertEquals(Long.valueOf(1), conflict.conflicts());
            assertFalse(conflict.canApply());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> jobs.submitScopedReassignment(selected, other, conflict.previewToken()));
            var mixedDocument = before.documents().get("east:mixed");
            var ambiguous =
                    store.previewScopedReassignment(
                            List.of(
                                    new LineageDocumentSelectionParam(
                                            mixedDocument.id(), mixedDocument.hash())),
                            other);
            assertEquals(Long.valueOf(1), ambiguous.conflicts());
            assertFalse(ambiguous.canApply());
            assertTrue(ambiguous.items().get(0).reason().contains("无法唯一识别"));
            var wrongSchema =
                    store.previewScopedReassignment(
                            selected, new ImportScope("OTHER", "R", version));
            assertEquals(Long.valueOf(2), wrongSchema.conflicts());
            assertSame(before, store.snapshot());
        }
    }

    @Test
    public void testIsolatesApplicationsPreservesLakeMappingsAndRefreshesNamesAcrossInstances()
            throws Exception {
        var source = source();
        var repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        try (var store = store(repository)) {
            assertNull(store.resolveImportScope(null, null, null));
            assertThrows(IllegalArgumentException.class, store::previewMetadata);
            Map<String, Object> legacyRule =
                    Map.of(
                            "format_version",
                            1,
                            "mappings",
                            List.of(Map.of("source", "S.T", "target", "S.B")));
            store.publishCatalog(legacyRule, store.previewCatalog(legacyRule).previewToken());
            var legacy =
                    new ImportFile(BusinessLine.EAST, "legacy.json", document("legacy", "S.T::ID"));
            store.importFiles(List.of(legacy), false);
            var catalogs = new AtomicReference<>(catalog("甲编号"));
            dqc(store, (DqcMetadataRepository) catalogs::get);
            assertTrue(store.metadata().enabled());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.resolveImportScope(null, null, null));
            assertThrows(IllegalStateException.class, () -> store.publishMetadata("bad"));
            store.publishMetadata(store.previewMetadata().previewToken());
            assertEquals("S.B", store.tableNameMapper().mappedTable("S.T"));
            assertEquals(
                    "not_applicable",
                    new LineageQueryServiceImpl(store).node("table:S.T", "raw").nameStatus());
            assertThrows(
                    IllegalArgumentException.class, () -> store.importFiles(List.of(legacy), true));
            assertEquals(
                    "UNKNOWN",
                    store.resolveImportScope("APP", "UNKNOWN", store.metadata().version())
                            .schema());
            var app = store.resolveImportScope("APP", "s", store.metadata().version());
            var other = store.resolveImportScope("OTHER", "s", store.metadata().version());
            var first = new ImportFile(app, "same.json", document("same", "S.T::ID"), null);
            var second = new ImportFile(other, "same.json", document("same", "S.T::ID"), null);
            assertEquals(
                    Long.valueOf(2), store.importFiles(List.of(first, second), true).changed());
            assertEquals(1, store.snapshot().documents().size());
            store.importFiles(
                    List.of(
                            first,
                            second,
                            new ImportFile(other, "b.json", document("b", "S.B::ID"), null)),
                    false);
            assertEquals(4, store.snapshot().documents().size());
            assertEquals(
                    Long.valueOf(2), store.importFiles(List.of(first, second), false).unchanged());
            var query = new LineageQueryServiceImpl(store);
            String aId = id("APP", "S.T::ID");
String bId = id("OTHER", "S.T::ID");

            assertEquals("甲编号", query.node(aId, "raw").chineseName());
            assertEquals("乙编号", query.node(bId, "mapped").chineseName());
            assertEquals("APP", query.node(aId, "mapped").application());
            assertEquals("S.T::ID", query.node(aId, "mapped").qualifiedName());
            assertEquals(
                    aId,
                    store.snapshot()
                            .mapped()
                            .resolve(aId)); // Unscoped Excel rule is not guessed for new apps.
            assertEquals(
                    1L,
                    query.nodes(
                                    new LineageNodeFilterDO("甲编号", "column", "S", "all", ""),
                                    0,
                                    20,
                                    "",
                                    "",
                                    "raw")
                            .getTotalNum());
            assertEquals(
                    1L,
                    query.nodes(
                                    new LineageNodeFilterDO("甲编号", "column", "S", "all", ""),
                                    0,
                                    20,
                                    "",
                                    "",
                                    "mapped")
                            .getTotalNum());
            assertTrue(
                    query.lines("mapped").items().stream()
                            .anyMatch(row -> "APP / S".equals(row.name())));
            assertEquals(
                    "APP",
                    store.documents(app.key(), "", "", 0, 20)
                            .page()
                            .getList()
                            .get(0)
                            .application());
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            store.importFiles(
                                    List.of(
                                            new ImportFile(
                                                    app,
                                                    "wrong.json",
                                                    document("wrong", "Q.T::ID"),
                                                    null)),
                                    true));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.previewCatalog(Map.of("format_version", 1, "names", List.of())));

            Map<String, Object> scopedRule =
                    Map.of(
                            "format_version",
                            1,
                            "mappings",
                            List.of(
                                    Map.of(
                                            "source",
                                            "S.T",
                                            "target",
                                            "S.B",
                                            "source_application",
                                            "APP",
                                            "target_application",
                                            "OTHER")));
            store.publishCatalog(scopedRule, store.previewCatalog(scopedRule).previewToken());
            assertEquals(id("OTHER", "S.B::ID"), store.snapshot().mapped().resolve(aId));
            assertEquals("乙B编号", query.node(aId, "mapped").chineseName());
            assertEquals(2, store.tableNameMapper().mappings().size());
            assertEquals("甲编号", query.node(aId, "raw").chineseName());
            var before = store.snapshot();
            catalogs.set(catalog("新甲编号"));
            try (var peer =
                    store(
                            com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                    source, "sqlite", ""))) {
                store.publishMetadata(store.previewMetadata().previewToken());
                assertSame(before.raw(), store.snapshot().raw());
                assertSame(
                        before.mapped().projectedGraph(),
                        store.snapshot().mapped().projectedGraph());
                assertTrue(peer.refreshIfChanged());
                assertEquals(
                        "新甲编号", new LineageQueryServiceImpl(peer).node(aId, "raw").chineseName());
                assertEquals(2, peer.tableNameMapper().mappings().size());
            }
            assertThrows(
                    IllegalStateException.class, () -> store.importFiles(List.of(first), false));
            assertEquals("新甲编号", query.node(aId, "raw").chineseName());
            var metadataFingerprint = store.metadata().fingerprint();
            assertEquals(metadataFingerprint, store.metadata().fingerprint());
            assertEquals(2, store.tableNameMapper().mappings().size());
            store.publishCatalog(scopedRule, store.previewCatalog(scopedRule).previewToken());
            var unchanged = store.previewMetadata();
            assertFalse(unchanged.changed());
            assertFalse(store.publishMetadata(unchanged.previewToken()).changed());
            var stable = store.snapshot();
            dqc(
                    store,
                    (DqcMetadataRepository)
                            () -> {
                                throw new IllegalStateException("DQC unavailable");
                            });
            assertThrows(IllegalStateException.class, store::previewMetadata);
            assertSame(stable, store.snapshot());
        }
        try (var reopened =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            assertEquals(
                    "新甲编号",
                    new LineageQueryServiceImpl(reopened)
                            .node(id("APP", "S.T::ID"), "raw")
                            .chineseName());
            assertEquals(4, reopened.snapshot().documents().size());
        }
    }

    @Test
    public void testMigratesLegacyDocumentsAndRecoversScopedUploadAndJobs() throws Exception {
        var source = source();
        var repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        var root = temporary.newFolder("uploads").toPath();
        try (var store = store(repository);
                var jobs = new LineageImportJobServiceImpl(store)) {
            String original = document("old", "S.T::ID");
            store.importFiles(
                    List.of(new ImportFile(BusinessLine.EAST, "old.json", original)), false);
            dqc(store, (DqcMetadataRepository) () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            var scope = store.resolveImportScope("APP", "S", store.metadata().version());
            var applicationOnly = store.resolveImportScope("APP", null, store.metadata().version());
            var old = store.snapshot().documents().get("east:old");
            var selected = List.of(new LineageDocumentSelectionParam(old.id(), old.hash()));
            var preview = store.previewScopedReassignment(selected, scope);
            assertTrue(preview.canApply());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.validateScopedReassignment(selected, scope, "bad"));
            String moved = jobs.submitScopedReassignment(selected, scope, preview.previewToken());
            await(jobs, moved);
            var retained = store.snapshot().documents().get(scope.key() + ":old");
            assertEquals(old.original(), retained.original());
            assertEquals("APP", retained.normalized().metadata().get("application"));
            assertEquals("S.T::ID", retained.normalized().derivations().get(0).target());
            assertFalse(store.snapshot().documents().containsKey("east:old"));
            assertEquals(
                    Long.valueOf(1),
                    store.previewScopedReassignment(
                                    List.of(
                                            new LineageDocumentSelectionParam(
                                                    retained.id(), retained.hash())),
                                    scope)
                            .unchanged());
            var q = new ImportScope("APP", "Q", store.metadata().version());
            assertEquals(
                    Long.valueOf(1),
                    store.previewScopedReassignment(
                                    List.of(
                                            new LineageDocumentSelectionParam(
                                                    retained.id(), retained.hash())),
                                    q)
                            .conflicts());
            byte[] content =
                    document("uploaded", "NEW_DATA.T::ID")
                            .replace("X.INPUT::ID", "X.INPUT::*")
                            .getBytes(StandardCharsets.UTF_8);
            String session;
            try (var uploads = new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs)) {
                var created =
                        uploads.createScoped(
                                List.of(
                                        new LineageUploadFileParam(
                                                "folder/u.json", content.length, 0)),
                                applicationOnly);
                session = created.id();
                assertEquals("APP", created.application());
                assertEquals("", created.schema());
                uploads.upload(session, 0, new ByteArrayInputStream(content), content.length);
            }
            try (var uploads = new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs)) {
                assertEquals(
                        Long.valueOf(scope.catalogVersion()),
                        uploads.get(session).catalogVersion());
                assertEquals("", uploads.get(session).schema());
                await(jobs, uploads.submit(session, true, jobs).id());
                assertEquals("validated", uploads.get(session).status());
                await(jobs, uploads.submit(session, false, jobs).id());
                assertEquals("succeeded", uploads.get(session).status());
            }
            assertTrue(
                    store.snapshot()
                            .documents()
                            .containsKey(
                                    new ImportScope("APP", "NEW_DATA", scope.catalogVersion()).key()
                                            + ":uploaded"));
        }
    }

    @Test
    public void testVersionNineRequiresOfflineMigrationWithoutChangingDocuments() throws Exception {
        var source = source();
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            store.importFiles(
                    List.of(
                            new ImportFile(
                                    BusinessLine.EAST, "old.json", document("old", "S.T::ID"))),
                    false);
        }
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("ALTER TABLE documents DROP COLUMN application");
            sql.execute("ALTER TABLE documents DROP COLUMN import_schema");
            sql.execute("ALTER TABLE documents DROP COLUMN identity_version");
            sql.execute("UPDATE schema_version SET version=9");
        }
        assertThrows(
                com.icbc.val.common.exception.LineageStorageException.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""));
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var row =
                        sql.executeQuery(
                                "SELECT id,version FROM documents CROSS JOIN schema_version")) {
            assertTrue(row.next());
            assertEquals("east:old", row.getString(1));
            assertEquals(9, row.getInt(2));
            assertFalse(row.next());
        }
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("PRAGMA table_info(documents)")) {
            while (rows.next()) {
                assertFalse(
                        List.of("application", "import_schema", "identity_version")
                                .contains(rows.getString("name")));
            }
        }
    }

    private void dqc(LineageServiceImpl store, DqcMetadataRepository repository) throws Exception {
        var field = LineageServiceImpl.class.getDeclaredField("dqcRepository");
        field.setAccessible(true);
        field.set(store, repository);
    }

    @Test
    public void testSqlBusinessLabelsRemainInsideTheirApplication() throws Exception {
        try (var store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source(), "sqlite", ""))) {
            dqc(store, () -> catalog("甲编号"));
            store.publishMetadata(store.previewMetadata().previewToken());
            String fixture;
            try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
                fixture = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            var app = store.resolveImportScope("APP", "S", store.metadata().version());
            var other = store.resolveImportScope("OTHER", "S", store.metadata().version());
            store.importFiles(
                    List.of(
                            new ImportFile(app, "scope.json", fixture, null),
                            new ImportFile(
                                    other, "scope.json", fixture.replace("保函", "其他应用专用"), null)),
                    false);
            var queries = new LineageQueryServiceImpl(store);
            var tags = queries.businessTags("", 0, 50, id("APP", "S.ORG::X"), "mapped");
            assertTrue(tags.page().getList().stream().anyMatch(item -> "保函".equals(item.name())));
            assertFalse(
                    tags.page().getList().stream().anyMatch(item -> "其他应用专用".equals(item.name())));
            var graph =
                    queries.businessLineage(
                            id("APP", "S.ORG::X"),
                            "保函",
                            "upstream",
                            new LineageTraversalDO(3, 100, false, 100),
                            "raw",
                            "proven");
            assertTrue(
                    graph.nodes().stream()
                            .filter(item -> !"constant".equals(item.type()))
                            .allMatch(item -> "APP".equals(item.application())));
            assertTrue(
                    graph.nodes().stream().anyMatch(item -> item.id().equals(id("APP", "S.A::X"))));
            assertFalse(
                    graph.nodes().stream().anyMatch(item -> item.id().equals(id("APP", "S.B::X"))));
        }
    }

    private SQLiteDataSource source() throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
    }

    private LineageServiceImpl store(LineageRepositoryImpl repository) {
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

    private DqcMetadataCatalog catalog(String name) {
        return new DqcMetadataCatalog(
                true,
                List.of(
                        new DqcTable("1", "APP", "db@S", "T", "甲表", "1", "Y"),
                        new DqcTable("2", "OTHER", "db@S", "T", "乙表", "1", "Y"),
                        new DqcTable("3", "OTHER", "db@S", "B", "乙B表", "1", "Y"),
                        new DqcTable("4", "APP", "db@Q", "T", "其他schema", "1", "Y")),
                List.of(
                        new DqcColumn("1", "1", "ID", name, "1"),
                        new DqcColumn("2", "2", "ID", "乙编号", "1"),
                        new DqcColumn("3", "3", "ID", "乙B编号", "1")));
    }

    private String document(String dataset, String target) {
        return """
                {"schema_version":"1.0","dataset_id":"%s","script_name":"sample.sql",
                "derivations":[{"target":"%s","sources":[{"kind":"column","ref":"X.INPUT::ID","path":"p"}],
                "transform_logic":{"p":{"expression":"i.ID","sql":"select i.ID from X.INPUT i"}}}]}
                """
                .formatted(dataset, target);
    }

    private String id(String app, String ref) {
        return "column:" + ScopedReference.encode(app, ref);
    }

    private void await(LineageImportJobServiceImpl jobs, String id) throws Exception {
        for (int i = 0; i < 400; i++) {
            jobs.recoverPending();
            var status = jobs.get(id);
            if (List.of("failed", "succeeded").contains(status.status())) {
                assertEquals(String.valueOf(status), "succeeded", status.status());
                return;
            }
            Thread.sleep(25);
        }
        fail("job did not complete: " + jobs.get(id));
    }
}
