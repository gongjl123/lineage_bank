package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.param.*;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

public class LineageOnDemandModeIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private SQLiteDataSource source;
    private LineageRepositoryImpl actual;
    private LineageRepository transport;
    private LineageServiceImpl seed;
    private LineageReadRepositoryImpl reads;

    private LineageDocumentConverter adapter() {
        return new LineageDocumentConverter(
                new LineageJsonParser(),
                new LineageSchemaValidator(),
                new LineageSemanticValidator());
    }

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
        }
        actual = LineageLocalStorage.open(source, "sqlite", "");
        transport = mock(LineageRepository.class, delegatesTo(actual));
        seed =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            seed.importFiles(
                    List.of(
                            new ImportFile(
                                    BusinessLine.EAST,
                                    "business.json",
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
        QueryProjectionFixture.prepare(source, seed);
        reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        clearInvocations(transport);
    }

    @After
    public void close() {
        actual.close();
    }

    private LineageServiceImpl start() {
        return start(LineagePublicationLimitsDO.defaults());
    }

    private LineageServiceImpl start(LineagePublicationLimitsDO limits) {
        return new LineageServiceImpl(
                transport,
                adapter(),
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty(),
                "on-demand",
                reads,
                limits);
    }

    private LineageQueryServiceImpl queries(LineageServiceImpl store) {
        return new LineageQueryServiceImpl(store, reads, false, false, false, false, "on-demand");
    }

    private ImportFile added() {
        return new ImportFile(
                BusinessLine.EAST,
                "added.json",
                """
            {"schema_version":"1.0","dataset_id":"added","script_name":"added.sql","derivations":[
              {"target":"S.ADDED::X","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],"transform_logic":{}}]}
            """);
    }

    private void unloaded(LineageServiceImpl store) throws Exception {
        assertNull(store.snapshot().raw());
        assertNull(store.snapshot().mapped());
        assertTrue(store.snapshot().documents().isEmpty());
        assertTrue(
                "Lake mappings must not remain in the online snapshot",
                store.snapshot().catalog().mapper().mappings().isEmpty());
        for (String name : List.of("publicationState", "publicationBudget")) {
            var f = LineageServiceImpl.class.getDeclaredField(name);
            f.setAccessible(true);
            assertNull(((ThreadLocal<?>) f.get(store)).get());
        }
    }

    @Test
    public void testChangedMappingRecomputesDefinitionsWithoutANewImport() throws Exception {
        reads.useCurrentMappings(source);
        var store = start();
        var revision = actual.revision();
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("INSERT INTO fsis_table_mappings VALUES('S.ORG','S.NEW','[]')");
            statement.execute("UPDATE query_records SET detail='{}' WHERE kind='MAPPING_SUMMARY'");
        }
        var query = queries(store);
        var root = query.node("table:S.ORG", "mapped");
        assertEquals("table:S.NEW", root.id());
        long expectedDefinitions = ((Number) seed.snapshot().mapped().definitions("table:S.ORG", 0, 10, "").get("total")).longValue();
        assertTrue(expectedDefinitions > 0);
        assertEquals(expectedDefinitions, query.definitions(root.id(), 0, 10, "", "mapped").page().getTotalNum());
        assertEquals(revision, actual.revision());
        assertFalse(reads.mappingsChanged(revision));
        verify(transport, times(1)).publishQueryProjection(any(), any(), eq(revision));
        unloaded(store);
    }

    private void equal(Object expected, Object actual) throws Exception {
        assertEquals(
                json.readTree(json.writeValueAsBytes(expected)),
                json.readTree(json.writeValueAsBytes(actual)));
    }

    @Test
    public void testStartupDoesNotLoadDocumentsAndModeForcesAllDatabaseQueries() throws Exception {
        var store = start();
        unloaded(store);
        verify(transport).loadState(false);
        verify(transport, never()).loadState(true);
        var current = queries(store);
        var old = new LineageQueryServiceImpl(seed);
        for (String view : List.of("raw", "mapped")) {
            equal(old.stats(view), current.stats(view));
            equal(
                    old.graph(
                            "column:S.ORG::X",
                            "both",
                            new LineageTraversalDO(3, 30, true, 30),
                            "保函",
                            view),
                    current.graph(
                            "column:S.ORG::X",
                            "both",
                            new LineageTraversalDO(3, 30, true, 30),
                            "保函",
                            view));
            equal(
                    old.businessLineage(
                            "column:S.ORG::X",
                            "保函",
                            "upstream",
                            new LineageTraversalDO(3, 30, true, 30),
                            view,
                            "proven"),
                    current.businessLineage(
                            "column:S.ORG::X",
                            "保函",
                            "upstream",
                            new LineageTraversalDO(3, 30, true, 30),
                            view,
                            "proven"));
        }
        var persisted =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        equal(persisted.documents("", "", "", 0, 20), store.documents("", "", "", 0, 20));
        String id = seed.snapshot().documents().keySet().iterator().next();
        equal(seed.document(id, true), store.document(id, true));
        equal(persisted.document(id, false), store.document(id, false));
        var identity = new AssetLineageTableParam("ORG", "", "", "", "mapped");
        var assets =
                new AssetLineageQueryServiceImpl(
                        store, current, reads, false, false, false, "on-demand");
        equal(
                new AssetLineageQueryServiceImpl(seed, old).summary(identity, 0, 20),
                assets.summary(identity, 0, 20));
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.executeUpdate("DELETE FROM query_state");
        }
        assertThrows(LineageReadProjectionException.class, this::start);
        var rollback =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        assertNotNull(rollback.snapshot().raw());
    }

    @Test
    public void testImportsDeletesReassignmentsAndCatalogChangesKeepOnlyMetadata()
            throws Exception {
        var store = start();
        var old = store.pinSnapshot();
        assertEquals(Long.valueOf(1), store.importFiles(List.of(added()), false).added());
        assertSame(old, store.snapshot());
        assertThrows(LineageReadVersionException.class, () -> queries(store).stats("mapped"));
        store.unpinSnapshot();
        unloaded(store);
        assertEquals(Long.valueOf(2), queries(store).stats("mapped").documents());
        assertEquals(Long.valueOf(1), store.importFiles(List.of(added()), false).unchanged());
        unloaded(store);
        var row =
                actual.loadDocuments().stream()
                        .filter(d -> "east:added".equals(d.id()))
                        .findFirst()
                        .orElseThrow();
        var selected = List.of(new LineageDocumentSelectionParam(row.id(), row.hash()));
        var preview = store.previewReassignment(selected, BusinessLine.YBT);
        store.reassign(selected, BusinessLine.YBT, preview.previewToken());
        unloaded(store);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.B")));
        var catalog = store.previewCatalog(patch);
        assertTrue(store.publishCatalog(patch, catalog.previewToken()).changed());
        unloaded(store);
        assertFalse(
                store.publishCatalog(patch, store.previewCatalog(patch).previewToken()).changed());
        var remove =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "operation", "delete")));
        store.publishCatalog(remove, store.previewCatalog(remove).previewToken());
        unloaded(store);
        store.deleteDocuments(new LineageDocumentIds(List.of("missing")));
        store.deleteDocuments(new LineageDocumentIds(List.of("ybt:added")));
        unloaded(store);
        var rollback =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        equal(
                new LineageQueryServiceImpl(rollback)
                        .graph(
                                "column:S.ORG::X",
                                "both",
                                new LineageTraversalDO(4, 30, true, 30),
                                "保函",
                                "mapped"),
                queries(store)
                        .graph(
                                "column:S.ORG::X",
                                "both",
                                new LineageTraversalDO(4, 30, true, 30),
                                "保函",
                                "mapped"));
        assertEquals(1, rollback.snapshot().documents().size());
    }

    @Test
    public void testPublicationNeverExposesItsWorkingGraphAndOtherInstancesRefreshOnlyMetadata()
            throws Exception {
        var store = start();
        var second = start();
        var before = store.snapshot().revision();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var block = new AtomicBoolean();
        var result =
                new FutureTask<>(
                        () ->
                                store.importFiles(
                                        List.of(added()),
                                        false,
                                        event -> {
                                            if ("building".equals(event.phase())
                                                    && block.compareAndSet(false, true)) {
                                                entered.countDown();
                                                try {
                                                    if (!release.await(10, TimeUnit.SECONDS)) {
                                                        throw new AssertionError(
                                                                "reader did not complete");
                                                    }
                                                } catch (InterruptedException failure) {
                                                    throw new RuntimeException(failure);
                                                }
                                            }
                                        }));
        var worker = new Thread(result);
        worker.start();
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertNull(store.snapshot().raw());
            assertTrue(store.snapshot().documents().isEmpty());
            assertEquals(Long.valueOf(1), queries(store).stats("mapped").documents());
            assertEquals(before, store.snapshot().revision());
        } finally {
            release.countDown();
        }
        assertEquals(Long.valueOf(1), result.get(15, TimeUnit.SECONDS).added());
        unloaded(store);
        assertEquals(before, second.snapshot().revision());
        assertTrue(second.refreshIfChanged());
        unloaded(second);
        assertEquals(Long.valueOf(2), queries(second).stats("mapped").documents());
        assertFalse(second.refreshIfChanged());
    }

    @Test
    public void testBudgetsAndCalculationTimeoutsPreservePublishedDataAndClearWorkingState()
            throws Exception {
        var store = start(new LineagePublicationLimitsDO(1, 536870912, 500000, 2000000, 300));
        var before = actual.revision();
        assertThrows(
                LineagePublicationLimitException.class,
                () -> store.importFiles(List.of(added()), false));
        unloaded(store);
        assertEquals(before, actual.revision());
        var tiny = start(new LineagePublicationLimitsDO(5000, 1, 500000, 2000000, 300));
        assertThrows(
                LineagePublicationLimitException.class,
                () -> tiny.importFiles(List.of(added()), false));
        unloaded(tiny);
        var clock = new AtomicLong();
        var timed =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        clock::get,
                        new LineageRuntimeSettings(
                                LineageQueryMode.ON_DEMAND,
                                reads,
                                new LineagePublicationLimitsDO(
                                        5000, 536870912, 500000, 2000000, 1)));
        assertThrows(
                LineagePublicationLimitException.class,
                () ->
                        timed.importFiles(
                                List.of(added()),
                                false,
                                event -> {
                                    if ("validating".equals(event.phase())) {
                                        clock.set(TimeUnit.SECONDS.toNanos(2));
                                    }
                                }));
        unloaded(timed);
        assertEquals(before, actual.revision());
        clock.set(0);
        assertEquals(
                Long.valueOf(1),
                timed.importFiles(
                                List.of(added()),
                                false,
                                event -> {
                                    if (event.message().contains("数据已提交")) {
                                        clock.set(TimeUnit.SECONDS.toNanos(2));
                                    }
                                })
                        .added());
        unloaded(timed);
    }

    @Test
    public void testLostCommitResponsesAreConfirmedWithoutRetainingOrRepeatingCandidateGraphs()
            throws Exception {
        doAnswer(
                        call -> {
                            actual.applyChanges(
                                    call.<LineageDocumentChangesDO>getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5),
                                    call.getArgument(6));
                            throw new LineageStorageException(
                                    "lost", new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        doAnswer(
                        call -> {
                            actual.publishCatalog(
                                    call.getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5));
                            throw new LineageStorageException(
                                    "lost catalog response",
                                    new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .publishCatalog(any(), anyString(), any(), any(), any(), any());
        var store = start();
        var before = actual.revision();
        assertEquals(Long.valueOf(1), store.importFiles(List.of(added()), false).added());
        unloaded(store);
        assertEquals(before.revision() + 1, actual.revision().revision());
        verify(transport)
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        assertEquals(Long.valueOf(2), queries(store).stats("mapped").documents());
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.B")));
        assertTrue(
                store.publishCatalog(patch, store.previewCatalog(patch).previewToken()).changed());
        unloaded(store);
        assertEquals(before.revision() + 2, actual.revision().revision());
        verify(transport).publishCatalog(any(), anyString(), any(), any(), any(), any());
    }

    @Test
    public void testUncertainAsyncCommitRecoversFromItsOperationWithoutLoadingAnotherCandidate()
            throws Exception {
        var committed = new AtomicBoolean();
        var readable = new AtomicBoolean();
        doAnswer(
                        call -> {
                            actual.applyChanges(
                                    call.<LineageDocumentChangesDO>getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5),
                                    call.getArgument(6));
                            committed.set(true);
                            throw new LineageStorageException(
                                    "lost", new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        doAnswer(
                        call -> {
                            if (committed.get() && !readable.get()) {
                                throw new LineageStorageException("lookup unavailable");
                            }
                            return actual.committedRevision(call.getArgument(0));
                        })
                .when(transport)
                .committedRevision(anyString());
        var store = start();
        try (var jobs = new LineageImportJobServiceImpl(store)) {
            String id = jobs.submit(List.of(added()), false);
            for (int i = 0; i < 300; i++) {
                if ("reconciling".equals(actual.sharedRecord("jobs", id).data().get("status"))) {
                    break;
                }
                Thread.sleep(20);
            }
            assertEquals("reconciling", actual.sharedRecord("jobs", id).data().get("status"));
            readable.set(true);
            for (int i = 0; i < 300; i++) {
                jobs.recoverPending();
                if ("succeeded".equals(jobs.get(id).status())) {
                    break;
                }
                Thread.sleep(20);
            }
            assertEquals("succeeded", jobs.get(id).status());
            assertTrue(jobs.get(id).result().recovered());
        }
        unloaded(store);
        verify(transport, times(1)).loadForPublication(any(), any());
        verify(transport, times(1))
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
    }

    @Test
    public void testDqcPublicationScopedReassignmentAndMetadataRollbackWorkWithoutResidentGraphs()
            throws Exception {
        var store = start();
        var initial =
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                new DqcTable("a", "APP", "S", "ADDED", "表", "1", "Y"),
                                new DqcTable("b", "OTHER", "S", "ADDED", "表", "1", "Y")),
                        List.of());
        var metadata = new AtomicReference<>(initial);
        var field = LineageServiceImpl.class.getDeclaredField("dqcRepository");
        field.setAccessible(true);
        field.set(
                store,
                (com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository) metadata::get);
        store.publishMetadata(store.previewMetadata().previewToken());
        unloaded(store);
        var scope = store.resolveImportScope("APP", "S", store.metadata().version());
        store.importFiles(
                List.of(new ImportFile(scope, "scoped.json", added().content(), null)), false);
        unloaded(store);
        var row =
                reads.read(
                        store.snapshot().revision(),
                        s -> s.storedDocuments(List.of(scope.key() + ":added")).get(0));
        var selected = List.of(new LineageDocumentSelectionParam(row.id(), row.hash()));
        var destination = store.resolveImportScope("OTHER", null, store.metadata().version());
        var preview = store.previewScopedReassignment(selected, destination);
        store.reassignScoped(selected, destination, preview.previewToken());
        unloaded(store);
        var assets =
                new AssetLineageQueryServiceImpl(
                        store, queries(store), reads, false, false, false, "on-demand");
        assertEquals(
                "unique",
                assets.resolve(
                                new AssetLineageTableParam("ADDED", "OTHER", "S", "", "mapped"),
                                0,
                                20)
                        .status());
        assertEquals(
                "not_found",
                assets.resolve(new AssetLineageTableParam("ADDED", "APP", "S", "", "mapped"), 0, 20)
                        .status());
        metadata.set(
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                new DqcTable("a", "APP", "S", "ADDED", "新表名", "1", "Y"),
                                new DqcTable("b", "OTHER", "S", "ADDED", "表", "1", "Y")),
                        List.of()));
        store.publishMetadata(store.previewMetadata().previewToken());
        unloaded(store);
        metadata.set(initial);
        store.publishMetadata(store.previewMetadata().previewToken());
        unloaded(store);
        assertEquals(initial.fingerprint(), store.metadata().fingerprint());
    }

    @Test
    public void testBusinessLineReassignmentJobsExposeWritingBeforeAtomicPublication()
            throws Exception {
        reassignmentJobProgress(false);
    }

    @Test
    public void testApplicationReassignmentJobsExposeWritingBeforeAtomicPublication()
            throws Exception {
        reassignmentJobProgress(true);
    }

    private void reassignmentJobProgress(boolean scoped) throws Exception {
        var store = start();
        ImportScope destination = null;
        if (scoped) {
            var catalog =
                    new DqcMetadataCatalog(
                            true,
                            List.of(
                                    new DqcTable("a", "APP", "S", "ADDED", "表", "1", "Y"),
                                    new DqcTable("b", "OTHER", "S", "ADDED", "表", "1", "Y")),
                            List.of());
            var field = LineageServiceImpl.class.getDeclaredField("dqcRepository");
            field.setAccessible(true);
            field.set(
                    store,
                    (com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository)
                            () -> catalog);
            store.publishMetadata(store.previewMetadata().previewToken());
            store.importFiles(
                    List.of(
                            new ImportFile(
                                    store.resolveImportScope(
                                            "APP", "S", store.metadata().version()),
                                    "added.json",
                                    added().content(),
                                    null)),
                    false);
            destination = store.resolveImportScope("OTHER", "S", store.metadata().version());
        } else {
            store.importFiles(List.of(added()), false);
        }
        var row =
                actual.loadDocuments().stream()
                        .filter(d -> "added.json".equals(d.filename()))
                        .findFirst()
                        .orElseThrow();
        var selected = List.of(new LineageDocumentSelectionParam(row.id(), row.hash()));
        var preview =
                scoped
                        ? store.previewScopedReassignment(selected, destination)
                        : store.previewReassignment(selected, BusinessLine.YBT);
        var before = actual.revision();
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocked = new AtomicBoolean();
        doAnswer(
                        call -> {
                            java.util.function.Consumer<ImportProgress> progress =
                                    call.getArgument(2);
                            return actual.applyChanges(
                                    call.<LineageDocumentChangesDO>getArgument(0),
                                    call.getArgument(1),
                                    event -> {
                                        progress.accept(event);
                                        if ("writing".equals(event.phase())
                                                && blocked.compareAndSet(false, true)) {
                                            writing.countDown();
                                            try {
                                                assertTrue(release.await(10, TimeUnit.SECONDS));
                                            } catch (InterruptedException failure) {
                                                Thread.currentThread().interrupt();
                                                throw new AssertionError(failure);
                                            }
                                        }
                                    },
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5),
                                    call.getArgument(6));
                        })
                .when(transport)
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        try (var jobs = new LineageImportJobServiceImpl(store)) {
            String id =
                    scoped
                            ? jobs.submitScopedReassignment(
                                    selected, destination, preview.previewToken())
                            : jobs.submitReassignment(
                                    selected, BusinessLine.YBT, preview.previewToken());
            try {
                assertTrue(writing.await(10, TimeUnit.SECONDS));
                var status = jobs.get(id);
                assertEquals("running", status.status());
                assertEquals("writing", status.phase());
                assertEquals("正在比较新增、修改及受影响的数据", status.message());
                assertNull(status.result());
                assertEquals(before, actual.revision());
                assertEquals(before, store.snapshot().revision());
                equal(row.original(), store.document(row.id(), true).content());
            } finally {
                release.countDown();
            }
            for (int attempt = 0;
                    attempt < 500
                            && !List.of("succeeded", "failed").contains(jobs.get(id).status());
                    attempt++) {
                Thread.sleep(10);
            }
            var finished = jobs.get(id);
            assertEquals(String.valueOf(finished.error()), "succeeded", finished.status());
            assertEquals("complete", finished.phase());
            assertEquals(Long.valueOf(1), finished.result().changed());
            assertEquals(before.revision() + 1, actual.revision().revision());
        } finally {
            release.countDown();
        }
        unloaded(store);
        var moved =
                actual.loadDocuments().stream()
                        .filter(d -> "added.json".equals(d.filename()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(preview.items().get(0).destinationId(), moved.id());
        assertEquals(row.hash(), moved.hash());
        equal(row.original(), moved.original());
        assertFalse(actual.loadDocuments().stream().anyMatch(d -> d.id().equals(row.id())));
        equal(moved.original(), store.document(moved.id(), true).content());
        assertEquals(Long.valueOf(2), queries(store).stats("mapped").documents());
    }
}
