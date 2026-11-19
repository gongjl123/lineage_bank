package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.infrastructure.entity.*;
import org.apache.ibatis.cursor.Cursor;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.sql.*;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageRepositoryImplTest {
    private LineageJdbcFixture jdbc;
    private LineageRepositoryImpl repository;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Before
    public void setUp() throws Exception {
        jdbc = new LineageJdbcFixture();
        repository = jdbc.repository();
    }

    @After
    public void tearDown() {
        if (repository != null) {
            repository.close();
        }
    }

    @Test
    public void testCoordinationUsesHostConnectionAndRestoresItsNetworkTimeout() throws Exception {
        clearInvocations(jdbc.source, jdbc.connection);
        Assert.assertEquals(jdbc.revision, repository.revision());
        verify(jdbc.source).getConnection();
        verify(jdbc.source, never()).setLoginTimeout(anyInt());
        verify(jdbc.connection).setNetworkTimeout(any(), eq(10000));
        verify(jdbc.connection).setNetworkTimeout(any(), eq(0));
        verify(jdbc.connection).close();
        clearInvocations(jdbc.source, jdbc.connection);
        var exhausted = new SQLTransientConnectionException("Host pool exhausted");
        when(jdbc.source.getConnection()).thenThrow(exhausted);
        Assert.assertSame(
                exhausted,
                Assert.assertThrows(LineageStorageException.class, repository::revision)
                        .getCause());
        verify(jdbc.source).getConnection();
        verifyZeroInteractions(jdbc.connection);
    }

    @Test
    public void testLoadsDocumentsReusesUnchangedObjectAndChecksPublicationBudget()
            throws Exception {
        var document = StorageGraphFixture.document("doc", "S.A", "hash", false);
        var row =
                new LineageDocumentEntity(
                        "doc",
                        "EAST",
                        "doc.json",
                        "hash",
                        "original:doc:hash",
                        "normalized:doc:hash",
                        "[]",
                        Timestamp.from(document.updatedAt()),
                        null,
                        null,
                        "1");
        when(jdbc.storage.documents(anyString())).thenReturn(List.of(row));
        when(jdbc.storage.payload(anyString(), eq("original:doc:hash")))
                .thenReturn(new LineagePayloadEntity(document.originalJsonBytes()));
        when(jdbc.storage.payload(anyString(), eq("normalized:doc:hash")))
                .thenReturn(
                        new LineagePayloadEntity(json.writeValueAsBytes(document.normalized())));
        var loaded = repository.loadDocuments().get(0);
        Assert.assertEquals(document.normalized(), loaded.normalized());
        Assert.assertEquals(document.original(), loaded.original());
        var state = repository.loadState(true, jdbc.revision, Map.of("doc", loaded));
        Assert.assertSame(loaded, state.documents().get(0));
        verify(jdbc.storage, times(2)).payload(anyString(), anyString());
        when(jdbc.documents.allCount(anyString())).thenReturn(1L);
        when(jdbc.documents.publicationSizes(anyString(), anyString(), eq(false), anyInt()))
                .thenReturn(List.of(new LineagePublicationEntryEntity("doc", 200, 1, 1)));
        Assert.assertEquals(
                1,
                repository
                        .loadForPublication(jdbc.revision, LineagePublicationLimitsDO.defaults())
                        .state()
                        .documents()
                        .size());
        Cursor<LineageDocumentEntity> cursor = mock(Cursor.class);
        when(cursor.iterator()).thenReturn(List.of(row).iterator());
        when(jdbc.storage.publicationDocuments(anyString())).thenReturn(cursor);
        var visited = new ArrayList<LineageStoredDocumentDO>();
        var streamed =
                repository.visitForPublication(
                        jdbc.revision, LineagePublicationLimitsDO.defaults(), visited::add);
        Assert.assertEquals(1, visited.size());
        Assert.assertTrue(streamed.state().documents().isEmpty());
        verify(cursor).close();
        Assert.assertThrows(
                LineagePublicationLimitException.class,
                () ->
                        repository.loadForPublication(
                                jdbc.revision, new LineagePublicationLimitsDO(1, 100, 1, 1, 1)));
        Assert.assertEquals("gaussdb", repository.backend());
        Assert.assertEquals(14, repository.schemaVersion());
        Assert.assertNotNull(repository.fileContents());
    }

    @Test
    public void testLeaseUsesFenceAndDatabaseClockAndRejectsBusyWriter() throws Exception {
        var lease = repository.acquireWrite("operation", 120000);
        Assert.assertEquals(new WriteLease("operation", 7, 120000), lease);
        Assert.assertTrue(repository.renewWrite(lease));
        Assert.assertEquals(jdbc.revision, repository.recordUnchanged(lease, jdbc.revision));
        repository.releaseWrite(lease);
        String release =
                "UPDATE "
                        + jdbc.table("write_coordination")
                        + " SET owner=NULL,lease_until=0 WHERE id=1 AND owner=? AND fence=?";
        verify(jdbc.prepared.get(release)).setString(1, "operation");
        verify(jdbc.prepared.get(release)).setLong(2, 7);
        String acquire =
                "UPDATE "
                        + jdbc.table("write_coordination")
                        + " SET owner=?,fence=fence+1,lease_until=? WHERE id=1 AND (owner IS NULL OR lease_until<=?)";
        verify(jdbc.prepared.get(acquire)).setLong(2, 121000);
        jdbc.updates.put(acquire, 0);
        Assert.assertThrows(
                WriterBusyException.class, () -> repository.acquireWrite("other", 120000));
        verify(jdbc.connection).rollback();
        Assert.assertNull(repository.committedRevision("missing"));
        String committed =
                "SELECT epoch,revision,document_revision,catalog_version,publication_id FROM "
                        + jdbc.table("operation_publications")
                        + " WHERE operation_id=?";
        jdbc.results.put(committed, new Object[][] {{"source", 1L, 1L, 0L, "published"}});
        Assert.assertEquals(jdbc.revision, repository.committedRevision("operation"));
    }

    @Test
    public void testSharedRecordsEnforceQuotaAndCompareExpectedVersion() throws Exception {
        var first =
                repository.createSharedRecord(
                        "uploads",
                        "session",
                        Map.of("status", "uploading"),
                        true,
                        10,
                        new LineageSharedRecordLimitsDO(1000, 4, 100));
        Assert.assertEquals(2000, first.expiresAt());
        var next =
                repository.updateSharedRecord(first, Map.of("status", "cancelled"), false, 0, 1000);
        Assert.assertEquals(2, next.version());
        Assert.assertTrue(repository.deleteSharedRecord(next));
        String update =
                "UPDATE "
                        + jdbc.table("shared_records")
                        + " SET version=version+1,payload=?,active=?,reserved_bytes=?,updated_at=?,expires_at=? WHERE kind=? AND id=? AND version=? AND reserved_bytes>=? AND (active=1 OR ?=0)";
        verify(jdbc.prepared.get(update)).setLong(8, 1);
        jdbc.updates.put(update, 0);
        Assert.assertThrows(
                IllegalStateException.class,
                () -> repository.updateSharedRecord(first, Map.of(), false, 0, 0));
        String quota =
                "SELECT COUNT(*),COALESCE(SUM(reserved_bytes),0) FROM "
                        + jdbc.table("shared_records")
                        + " WHERE kind=? AND active=1";
        jdbc.results.put(quota, new Object[][] {{4L, 40L}});
        Assert.assertThrows(
                IllegalStateException.class,
                () ->
                        repository.createSharedRecord(
                                "uploads",
                                "full",
                                Map.of(),
                                true,
                                10,
                                new LineageSharedRecordLimitsDO(1000, 4, 100)));
        verify(jdbc.connection).rollback();
        String columns =
                "SELECT id,version,payload,updated_at,expires_at FROM "
                        + jdbc.table("shared_records");
        Object[][] stored = {{"session", 2L, "{\"status\":\"cancelled\"}", 1000L, 2000L}};
        jdbc.results.put(columns + " WHERE kind=? AND id=?", stored);
        jdbc.results.put(columns + " WHERE kind=? ORDER BY updated_at DESC,id LIMIT ?", stored);
        jdbc.results.put(
                columns
                        + " WHERE kind=? AND active=0 AND expires_at>0 AND expires_at<=? ORDER BY expires_at LIMIT ?",
                stored);
        Assert.assertEquals(
                "cancelled", repository.sharedRecord("uploads", "session").data().get("status"));
        Assert.assertEquals(1, repository.sharedRecords("uploads", false, 20).size());
        Assert.assertEquals(1, repository.expiredSharedRecords("uploads", 20).size());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> repository.sharedRecords("unknown", true, 20));
    }

    @Test
    public void testCatalogReadsMappingRowsAndPublishesOneVersion() throws Exception {
        var mappings =
                new TableNameMapper(
                        Map.of("S.A", "S.LAKE"),
                        Map.of("S.A", List.of("湖表")),
                        "",
                        "",
                        "database",
                        null);
        var bundle = new CatalogBundle(mappings, NameDictionary.empty());
        Assert.assertSame(mappings, repository.loadTableNameMapper(() -> mappings));
        Assert.assertTrue(repository.loadNameDictionary(NameDictionary::empty).entries().isEmpty());
        when(jdbc.storage.advanceCatalog(anyString(), anyLong())).thenReturn(1);
        Assert.assertEquals(1, repository.initializeCatalog(bundle));
        var catalog = ArgumentCaptor.forClass(LineageCatalogReleaseEntity.class);
        verify(jdbc.storage).insertCatalog(eq(jdbc.table("catalog_releases")), catalog.capture());
        Assert.assertEquals(1, catalog.getValue().version());
        Assert.assertTrue(catalog.getValue().note().contains("Initial"));
        Assert.assertNotNull(catalog.getValue().createdAt());
        Assert.assertTrue(catalog.getValue().summary().contains("fingerprint"));
        when(jdbc.storage.mappings(anyString()))
                .thenReturn(List.of(new LineageTableMappingEntity("S.A", "S.LAKE", "[\"湖表\"]")));
        Assert.assertEquals(
                "S.LAKE",
                repository.loadTableNameMapper(jdbc.revision, mappings).mappings().get("S.A"));
        jdbc.revision = new DatabaseRevision("source", 1, 1, 1, "published");
        when(jdbc.storage.catalogRelease(anyString(), eq(1L))).thenReturn(catalog.getValue());
        Assert.assertTrue(repository.loadState(false).documents().isEmpty());
        Assert.assertEquals(
                1, repository.loadTableNameMapper(TableNameMapper::empty).mappings().size());
        Assert.assertTrue(repository.loadNameDictionary(NameDictionary::empty).entries().isEmpty());
        Assert.assertEquals(2, repository.publishCatalog(1, bundle, ""));
        verify(jdbc.storage, times(2))
                .insertCatalog(eq(jdbc.table("catalog_releases")), catalog.capture());
        Assert.assertNull(catalog.getValue().note());
        Assert.assertEquals(
                2,
                repository
                        .publishCatalog(
                                bundle,
                                "update",
                                new WriteLease("op", 7, 120000),
                                jdbc.revision,
                                StorageGraphFixture.mapped(),
                                () -> {})
                        .catalogVersion());
    }

    @Test
    public void testDocumentPublicationAdvancesVersionAndDelegatesCommitToTransactionManager()
            throws Exception {
        var document = StorageGraphFixture.document("doc", "S.A", "hash", false);
        var issue = LineageIssue.of("TEST", "notice", "doc", "X", LineageIssue.Severity.WARNING);
        var graph =
                new LineageGraph(List.of(document.normalized()), List.of(issue), relation -> true);
        var progress = new ArrayList<ImportProgress>();
        var lease = new WriteLease("operation", 7, 120000);
        var published =
                repository.replaceAll(
                        List.of(document), graph, progress::add, lease, jdbc.revision);
        Assert.assertEquals(2, published.documentRevision());
        Assert.assertEquals(2, published.revision());
        Assert.assertEquals("committing", progress.get(progress.size() - 1).phase());
        verify(jdbc.transactions).commit(any());
        verify(jdbc.connection, never()).commit();
        Assert.assertEquals(
                2,
                repository
                        .applyChanges(
                                List.of(document),
                                List.of(),
                                graph,
                                ignored -> {},
                                lease,
                                jdbc.revision)
                        .revision());
        Assert.assertEquals(
                2,
                repository
                        .applyChanges(
                                List.of(document),
                                List.of(),
                                graph,
                                ignored -> {},
                                lease,
                                jdbc.revision,
                                StorageGraphFixture.mapped(document))
                        .revision());
        Assert.assertEquals(
                jdbc.revision,
                repository.publishQueryProjection(
                        StorageGraphFixture.mapped(document), lease, jdbc.revision));
        repository.replaceAll(List.of(document), graph);
        verify(jdbc.imports, atLeastOnce()).clearProjection(eq(jdbc.table("documents")));
    }

    @Test
    public void testReadFailureRetriesOnlyConnectionLossAndLeavesWritesRolledBack()
            throws Exception {
        when(jdbc.storage.documents(anyString()))
                .thenThrow(
                        new org.springframework.dao.DataAccessResourceFailureException(
                                "connection lost",
                                new java.sql.SQLTransientConnectionException(
                                        "connection lost", "08006")))
                .thenReturn(List.of());
        Assert.assertTrue(repository.loadDocuments().isEmpty());
        verify(jdbc.transactions).rollback(any());
        Assert.assertThrows(
                IllegalStateException.class,
                () ->
                        repository.replaceAll(
                                List.of(),
                                StorageGraphFixture.graph(),
                                ignored -> {},
                                new WriteLease("op", 7, 120000),
                                new DatabaseRevision("stale", 0, 0, 0, "")));
        verify(jdbc.transactions, times(2)).rollback(any());
        doThrow(new SQLException("offline")).when(jdbc.source).getConnection();
        Assert.assertThrows(LineageStorageException.class, repository::schemaVersion);
    }
}
