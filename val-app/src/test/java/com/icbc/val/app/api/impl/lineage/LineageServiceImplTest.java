package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;

import org.junit.Assert;
import com.icbc.val.api.lineage.param.*;
import com.icbc.val.common.exception.*;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.validator.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageServiceImplTest {
    @Mock private DqcMetadataRepository dqc;
    private LineageRepository repository;
    private LineageServiceImpl store;
    @Mock private LineageReadRepository reads;
    @Mock private LineageReadRepository.ReadSession session;

    @Before
    public void setUp() {
        store =
                LineageQueryFixture.store(
                        List.of(),
                        new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty()));
        repository = store.repository();
        configureWrites();
    }

    private void configureWrites() {
        lenient().when(repository.revision()).thenAnswer(call -> store.snapshot().revision());
        lenient()
                .when(repository.acquireWrite(anyString(), anyLong()))
                .thenAnswer(call -> new WriteLease(call.getArgument(0), 1, call.getArgument(1)));
        lenient().when(repository.renewWrite(any())).thenReturn(true);
        lenient()
                .when(repository.applyChanges(anyList(), anyList(), any(), any(), any(), any()))
                .thenAnswer(
                        call -> {
                            ((java.util.function.Consumer<ImportProgress>) call.getArgument(3))
                                    .accept(new ImportProgress("writing", 1, 1, "", "mock commit"));
                            return next(call.getArgument(5), false);
                        });
        lenient()
                .when(
                        repository.applyChanges(
                                anyList(), anyList(), any(), any(), any(), any(), any()))
                .thenAnswer(call -> next(call.getArgument(5), false));
        lenient()
                .when(repository.publishCatalog(any(), anyString(), any(), any()))
                .thenAnswer(call -> next(call.getArgument(3), true));
    }

    @After
    public void tearDown() {
        store.close();
    }

    @Test
    public void testInterruptedImportStopsBeforePublicationAndKeepsCurrentSnapshot()
            throws Exception {
        startOnDemand(List.of());
        var before = store.snapshot();
        var file = input("stopped", "S.A");
        try {
            Thread.currentThread().interrupt();
            Assert.assertThrows(
                    java.util.concurrent.CancellationException.class,
                    () -> store.importFiles(List.of(file), false));
            Assert.assertSame(before, store.snapshot());
            Assert.assertTrue(Thread.currentThread().isInterrupted());
            verify(repository, never())
                    .applyChanges(
                            any(LineageDocumentChangesDO.class),
                            any(),
                            any(),
                            any(),
                            any(),
                            any(),
                            any());
            verify(repository).releaseWrite(any());
        } finally {
            Thread.interrupted();
        }
        Assert.assertEquals(1, store.importFiles(List.of(file), false).changed().intValue());
    }

    @Test
    public void testInterruptedPublicationChecksCancellationInsideWriteTransaction()
            throws Exception {
        startOnDemand(List.of());
        var before = store.snapshot();
        doAnswer(
                        call -> {
                            Thread.currentThread().interrupt();
                            ((Runnable) call.getArgument(6)).run();
                            throw new AssertionError(
                                    "An interrupted publication continued past its checkpoint");
                        })
                .when(repository)
                .applyChanges(
                        any(LineageDocumentChangesDO.class),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        try {
            Assert.assertThrows(
                    java.util.concurrent.CancellationException.class,
                    () -> store.importFiles(List.of(input("stopped", "S.A")), false));
            Assert.assertSame(before, store.snapshot());
            verify(repository).releaseWrite(any());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void testImportValidatesWithoutPublishingThenCommitsOnlyChangedDocuments()
            throws Exception {
        var file = input("a", "S.A");
        var preview =
                store.importFiles(
                        List.of(file, new ImportFile(BusinessLine.EAST, "empty.json", "\uFEFF \n")),
                        true);
        Assert.assertEquals(1, preview.changed().intValue());
        Assert.assertEquals(1, preview.skippedEmpty().intValue());
        Assert.assertTrue(store.snapshot().documents().isEmpty());
        verify(repository, never()).acquireWrite(anyString(), anyLong());
        var progress = new ArrayList<ImportProgress>();
        Assert.assertEquals(
                1, store.importFiles(List.of(file), false, progress::add).changed().intValue());
        Assert.assertTrue(progress.stream().anyMatch(value -> "building".equals(value.phase())));
        var document = store.snapshot().documents().get("east:a");
        Assert.assertNotNull(document);
        Assert.assertEquals("a.sql", document.normalized().scriptName());
        Assert.assertEquals(0, store.importFiles(List.of(file), false).changed().intValue());
        Assert.assertEquals(
                1, store.importFiles(List.of(input("a", "S.NEW")), false).updated().intValue());
        var changed = ArgumentCaptor.forClass(List.class);
        verify(repository, times(2))
                .applyChanges(changed.capture(), eq(List.of()), any(), any(), any(), any());
        Assert.assertEquals("east:a", ((LineageStoredDocumentDO) changed.getValue().get(0)).id());
        Assert.assertEquals(
                1,
                store.deleteDocuments(new LineageDocumentIds(List.of("east:a")))
                        .changed()
                        .intValue());
        Assert.assertTrue(store.snapshot().documents().isEmpty());
        Assert.assertEquals(
                0,
                store.deleteDocuments(new LineageDocumentIds(List.of("missing")))
                        .changed()
                        .intValue());
    }

    @Test
    public void testFailedPublicationPreservesSnapshotAndUncertainCommitIsReported()
            throws Exception {
        var snapshot = store.snapshot();
        doThrow(new LineageStorageException("write failed"))
                .when(repository)
                .applyChanges(anyList(), anyList(), any(), any(), any(), any());
        Assert.assertThrows(
                LineageStorageException.class,
                () -> store.importFiles(List.of(input("a", "S.A")), false));
        Assert.assertSame(snapshot, store.snapshot());
        store.beginOperation("uncertain");
        when(repository.committedRevision("uncertain"))
                .thenReturn(null)
                .thenThrow(new LineageStorageException("read unavailable"));
        Assert.assertThrows(
                CommitUncertainException.class,
                () -> store.importFiles(List.of(input("a", "S.A")), false));
        Assert.assertSame(snapshot, store.snapshot());
        store.endOperation();
        verify(repository, times(2)).releaseWrite(any());
    }

    @Test
    public void testAlreadyCommittedOperationIsNotReplayedAndUnchangedResultIsRecorded()
            throws Exception {
        var file = input("a", "S.A");
        store.importFiles(List.of(file), false);
        store.beginOperation("unchanged");
        when(repository.recordUnchanged(any(), any())).thenAnswer(call -> call.getArgument(1));
        store.importFiles(List.of(file), false);
        verify(repository).recordUnchanged(any(), eq(store.snapshot().revision()));
        var committed = store.snapshot().revision();
        when(repository.committedRevision("unchanged")).thenReturn(committed);
        Assert.assertEquals(
                committed,
                Assert.assertThrows(
                                PublicationAlreadyCommitted.class,
                                () -> store.importFiles(List.of(file), false))
                        .revision());
        store.endOperation();
    }

    @Test
    public void testSameNameReviewReportsConflictAndRequiresConfirmedChoice() throws Exception {
        var file = input("a", "S.A");
        store.importFiles(List.of(file), false);
        String content = input("another", "S.NEW").content();
        var review =
                new ImportFile(
                        BusinessLine.EAST,
                        "a.json",
                        content,
                        null,
                        null,
                        new ImportDecision(null, null, null, null));
        Assert.assertTrue(
                store.importFiles(List.of(review), true).issues().stream()
                        .anyMatch(issue -> "IMPORT_NAME_CONFLICT".equals(issue.code())));
        Assert.assertThrows(
                LineageDataValidationException.class,
                () -> store.importFiles(List.of(review), false));
        String hash = com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(content);
        var selected =
                new ImportFile(
                        BusinessLine.EAST,
                        "a.json",
                        content,
                        null,
                        null,
                        new ImportDecision("add", null, null, hash));
        Assert.assertEquals(1, store.importFiles(List.of(selected), false).added().intValue());
        Assert.assertEquals(2, store.snapshot().documents().size());
        Assert.assertThrows(
                LineageDataValidationException.class,
                () -> store.importFiles(List.of(file, file), true));
    }

    @Test
    public void testDocumentReadsSearchAndReassignmentRetainOriginalContent() throws Exception {
        store.importFiles(List.of(input("a", "S.A")), false);
        var before = store.snapshot().documents().get("east:a");
        Assert.assertNotNull(store.document(before.id(), true).content());
        Assert.assertNotNull(store.document(before.id(), false).manifest());
        Assert.assertEquals(1, store.documents("EAST", "", "a.sql", 0, 20).page().getTotalNum());
        Assert.assertEquals(0, store.documents("YBT", "", "", 0, 20).page().getTotalNum());
        var param = new LineageDocumentQueryParam();
        param.setQ("a.sql");
        Assert.assertEquals(1, store.documents(param).page().getTotalNum());
        var selection = List.of(new LineageDocumentSelectionParam(before.id(), before.hash()));
        var preview = store.previewReassignment(selection, BusinessLine.YBT);
        Assert.assertTrue(preview.canApply());
        Assert.assertEquals(
                preview,
                store.validateReassignment(selection, BusinessLine.YBT, preview.previewToken()));
        Assert.assertEquals(
                1,
                store.reassign(selection, BusinessLine.YBT, preview.previewToken())
                        .changed()
                        .intValue());
        Assert.assertEquals(
                before.original(), store.snapshot().documents().get("ybt:a").original());
        Assert.assertThrows(
                IllegalArgumentException.class, () -> store.document(before.id(), false));
    }

    @Test
    public void testScopedImportUsesCurrentDqcApplicationsAndRecognizesTargetSchema()
            throws Exception {
        inject("dqcRepository", dqc);
        when(dqc.applications()).thenReturn(List.of("FSIS", "CORE"));
        var scope = store.resolveImportScope("FSIS", "", 1L);
        var original = input("a", "S.A");
        store.importFiles(
                List.of(new ImportFile(scope, "a.json", original.content(), null)), false);
        var stored = store.snapshot().documents().values().iterator().next();
        Assert.assertEquals("FSIS", stored.normalized().metadata().get("application"));
        Assert.assertEquals("S", stored.normalized().metadata().get("import_schema"));
        var selected = List.of(new LineageDocumentSelectionParam(stored.id(), stored.hash()));
        var target = store.resolveImportScope("CORE", "", 1L);
        var preview = store.previewScopedReassignment(selected, target);
        Assert.assertEquals(
                preview,
                store.validateScopedReassignment(selected, target, preview.previewToken()));
        Assert.assertEquals(
                1,
                store.reassignScoped(selected, target, preview.previewToken())
                        .changed()
                        .intValue());
        Assert.assertEquals(
                "CORE",
                store.snapshot()
                        .documents()
                        .values()
                        .iterator()
                        .next()
                        .normalized()
                        .metadata()
                        .get("application"));
        Assert.assertThrows(
                IllegalStateException.class, () -> store.resolveImportScope("FSIS", "S", 2L));
    }

    @Test
    public void testCatalogPreviewTokenBindsContentAndPublicationChangesOnlyMetadata()
            throws Exception {
        store.importFiles(List.of(input("a", "S.A")), false);
        var before = store.snapshot();
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.LAKE")));
        var preview = store.previewCatalog(patch);
        Assert.assertTrue(preview.changed());
        Assert.assertThrows(
                IllegalStateException.class, () -> store.publishCatalog(patch, "stale"));
        Assert.assertTrue(store.publishCatalog(patch, preview.previewToken()).changed());
        Assert.assertEquals(before.documents(), store.snapshot().documents());
        Assert.assertEquals("S.LAKE", store.tableNameMapper().mappings().get("S.A"));
        Assert.assertEquals(2, store.catalogs().version().longValue());
        var unchanged = store.previewCatalog(patch);
        Assert.assertFalse(store.publishCatalog(patch, unchanged.previewToken()).changed());
        Assert.assertFalse(store.metadata().enabled());
        Assert.assertTrue(store.applications().isEmpty());
        Assert.assertNull(store.resolveImportScope(null, null, null));
        Assert.assertThrows(IllegalArgumentException.class, store::previewMetadata);
    }

    @Test
    public void testRefreshPinnedRequestRetainsOldSnapshotUntilUnpinned() throws Exception {
        store.configureReadinessLimits(1000);
        Assert.assertTrue(store.clusterStatus().ready());
        var pinned = store.pinSnapshot();
        var next = next(pinned.revision(), false);
        when(repository.revision()).thenReturn(next);
        when(repository.loadState(eq(true), eq(pinned.revision()), anyMap()))
                .thenReturn(new LoadedState(next, List.of(), pinned.catalog()));
        Assert.assertTrue(store.refreshIfChanged());
        Assert.assertSame(pinned, store.snapshot());
        store.unpinSnapshot();
        Assert.assertEquals(next, store.snapshot().revision());
        Assert.assertFalse(store.refreshIfChanged());
        when(repository.revision()).thenThrow(new LineageStorageException("offline"));
        store.scheduledRefresh();
        Assert.assertFalse(store.clusterStatus().ready());
        Assert.assertEquals("refresh_failed", store.clusterStatus().readinessReason());
    }

    @Test
    public void testLegacyImportReusesHistoryIdentityAndRelocatesValidationIssues()
            throws Exception {
        var converter = mock(LineageDocumentConverter.class);
        var input = input("legacy", "S.A");
        var normalized =
                converter().parseAndNormalize(input.content(), input.filename(), input.line());
        var original = normalized.original().deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) original).remove("schema_version");
        var warning =
                LineageIssue.of(
                        "WARNING", "review", "legacy.json", "X", LineageIssue.Severity.WARNING);
        when(converter.parseAndNormalize(anyString(), anyString(), any()))
                .thenReturn(
                        new NormalizedDocument(
                                input.filename(),
                                input.line(),
                                original,
                                normalized.document(),
                                List.of(warning)));
        inject("adapter", converter);
        store.importFiles(List.of(input), false);
        var stored = store.snapshot().documents().values().iterator().next();
        Assert.assertFalse(stored.hasOriginalSchemaVersion());
        Assert.assertEquals(0, store.importFiles(List.of(input), true).changed().intValue());
        var selection = List.of(new LineageDocumentSelectionParam(stored.id(), stored.hash()));
        var preview = store.previewReassignment(selection, BusinessLine.YBT);
        store.reassign(selection, BusinessLine.YBT, preview.previewToken());
        Assert.assertEquals(
                "ybt:legacy",
                store.snapshot().documents().get("ybt:legacy").issues().get(0).document());
        // 准备校验只取命中的旧文档，仍保留历史路径别名。
        startOnDemand(List.of(stored));
        inject("adapter", converter);
        when(session.documentMatches(any())).thenReturn(List.of(stored));
        Assert.assertEquals(0, store.importFiles(List.of(input), true).changed().intValue());
        verify(session).documentMatches(any());
    }

    @Test
    public void testOnDemandPublicationReleasesFullGraphAndReadsDocumentPagesFromRepository()
            throws Exception {
        startOnDemand(List.of());
        when(session.documents(any()))
                .thenReturn(
                        new LineageDocumentPageDO(
                                1,
                                1,
                                0,
                                List.of(
                                        new LineageProjectionRecordDO(
                                                "east:a",
                                                Map.of(
                                                        "dataset_id",
                                                        "east:a",
                                                        "filename",
                                                        "a.json")))));
        when(session.document("east:a", true))
                .thenReturn(
                        new LineageProjectionRecordDO(
                                "east:a",
                                Map.of(
                                        "dataset_id",
                                        "east:a",
                                        "content",
                                        Map.of("dataset_id", "a"))));
        Assert.assertEquals(
                1, store.documents(new LineageDocumentQueryParam()).page().getTotalNum());
        Assert.assertNotNull(store.document("east:a", true).content());
        var progress = new ArrayList<ImportProgress>();
        Assert.assertEquals(
                1,
                store.importFiles(List.of(input("a", "S.A")), false, progress::add)
                        .changed()
                        .intValue());
        Assert.assertNull(store.snapshot().raw());
        Assert.assertNull(store.snapshot().mapped());
        Assert.assertTrue(store.snapshot().documents().isEmpty());
        Assert.assertTrue(
                progress.stream().anyMatch(event -> "mock commit".equals(event.message())));
        verify(repository).loadForPublication(any(), any());
        verify(repository)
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
    public void testOnDemandMetadataRefreshPreviewsThenPublishesDqcSnapshot() throws Exception {
        startOnDemand(List.of());
        inject("dqcRepository", dqc);
        when(dqc.load()).thenReturn(new DqcMetadataCatalog(true, List.of(), List.of()));
        when(session.documentFingerprint("")).thenReturn("documents");
        var preview = store.previewMetadata();
        Assert.assertTrue(preview.changed());
        Assert.assertTrue(store.publishMetadata(preview.previewToken()).changed());
        Assert.assertTrue(store.metadata().enabled());
        Assert.assertTrue(store.snapshot().documents().isEmpty());
        verify(repository)
                .publishCatalog(
                        any(), eq("Refresh read-only DQC metadata"), any(), any(), any(), any());
        verify(session, atLeastOnce()).legacyDocumentCount();
    }

    @Test
    public void testOnDemandReassignmentPreviewUsesSelectedRowsAndFingerprint() throws Exception {
        store.importFiles(List.of(input("a", "S.A")), false);
        var stored = store.snapshot().documents().values().iterator().next();
        startOnDemand(List.of(stored));
        when(session.storedDocuments(List.of(stored.id()))).thenReturn(List.of(stored));
        when(session.documentFingerprint(anyString())).thenReturn("preview-fingerprint");
        var selection = List.of(new LineageDocumentSelectionParam(stored.id(), stored.hash()));
        Assert.assertEquals(
                "preview-fingerprint",
                store.previewReassignment(selection, BusinessLine.YBT).previewToken());
        inject("dqcRepository", dqc);
        when(dqc.applications()).thenReturn(List.of("FSIS"));
        var scope = store.resolveImportScope("FSIS", "S", 1L);
        Assert.assertTrue(store.previewScopedReassignment(selection, scope).canApply());
    }

    private void inject(String name, Object dependency) throws ReflectiveOperationException {
        var field = LineageServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(store, dependency);
    }

    private void startOnDemand(List<LineageStoredDocumentDO> documents) {
        var stats = store.snapshot().raw().stats();
        store.close();
        repository = mock(LineageRepository.class);
        var catalog = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        var revision = new DatabaseRevision("demand", 1, 1, 1, "published");
        var loaded = new LoadedState(revision, documents, catalog);
        when(repository.loadState(false)).thenReturn(new LoadedState(revision, List.of(), catalog));
        lenient()
                .when(repository.loadTableNameMapper(any(DatabaseRevision.class), any()))
                .thenReturn(catalog.mapper());
        var sizes = new LinkedHashMap<String, LineagePublicationSizeDO>();
        documents.forEach(
                doc ->
                        sizes.put(
                                doc.id(),
                                new LineagePublicationSizeDO(
                                        1, 1024, doc.normalized().derivations().size(), 1)));
        lenient()
                .when(repository.loadForPublication(any(), any()))
                .thenReturn(new LineagePublicationInputDO(loaded, sizes));
        when(reads.read(any(), any()))
                .thenAnswer(
                        call ->
                                ((java.util.function.Function<
                                                        LineageReadRepository.ReadSession, Object>)
                                                call.getArgument(1))
                                        .apply(session));
        lenient()
                .when(reads.readForPreparation(any(), any(), any()))
                .thenAnswer(
                        call ->
                                ((java.util.function.Function<
                                                        LineageReadRepository.ReadSession, Object>)
                                                call.getArgument(2))
                                        .apply(session));
        when(session.records(any()))
                .thenReturn(
                        new LineageRecordPageDO(
                                1,
                                1,
                                0,
                                0,
                                0,
                                0,
                                List.of(new LineageProjectionRecordDO("stats", stats))));
        lenient().when(session.revision()).thenReturn(revision);
        store =
                new LineageServiceImpl(
                        repository,
                        converter(),
                        new DruidValueLineageDecider(),
                        catalog.mapper(),
                        catalog.dictionary(),
                        "on-demand",
                        reads,
                        LineagePublicationLimitsDO.defaults());
        configureWrites();
        lenient()
                .when(
                        repository.applyChanges(
                                any(LineageDocumentChangesDO.class),
                                any(),
                                any(),
                                any(),
                                any(),
                                any(),
                                any()))
                .thenAnswer(
                        call -> {
                            ((Runnable) call.getArgument(6)).run();
                            ((java.util.function.Consumer<ImportProgress>) call.getArgument(2))
                                    .accept(new ImportProgress("writing", 1, 1, "", "mock commit"));
                            return next(call.getArgument(4), false);
                        });
        lenient()
                .when(repository.publishCatalog(any(), anyString(), any(), any(), any(), any()))
                .thenAnswer(
                        call -> {
                            ((Runnable) call.getArgument(5)).run();
                            return next(call.getArgument(3), true);
                        });
    }

    private LineageDocumentConverter converter() {
        return new LineageDocumentConverter(
                new LineageJsonParser(),
                new LineageSchemaValidator(),
                new LineageSemanticValidator());
    }

    private DatabaseRevision next(DatabaseRevision previous, boolean catalog) {
        return new DatabaseRevision(
                previous.epoch(),
                previous.revision() + 1,
                previous.documentRevision() + (catalog ? 0 : 1),
                previous.catalogVersion() + (catalog ? 1 : 0),
                "published");
    }

    static ImportFile input(String id, String source) {
        String content =
                "{\"schema_version\":\"1.0\",\"dataset_id\":\""
                        + id
                        + "\",\"script_name\":\""
                        + id
                        + ".sql\",\"derivations\":[{\"target\":\"S.B::X\",\"sources\":[{\"kind\":\"column\",\"ref\":\""
                        + source
                        + "::X\",\"path\":\"p\"}],\"transform_logic\":{\"p\":{\"expression\":\"X\",\"sql_fragment\":\"SELECT X FROM "
                        + source
                        + "\"}}}]}";
        return new ImportFile(BusinessLine.EAST, id + ".json", content);
    }
}
