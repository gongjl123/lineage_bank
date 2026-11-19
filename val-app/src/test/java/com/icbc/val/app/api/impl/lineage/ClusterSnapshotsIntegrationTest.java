package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.sql.*;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

public class ClusterSnapshotsIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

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

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
    }

    private ImportFile file(String name) {
        return new ImportFile(
                BusinessLine.EAST,
                name + ".json",
                """
                {"schema_version":"1.0","dataset_id":"%s","script_name":"test.sql",
                 "derivations":[{"target":"S.BD_ODS_ACCOUNT::ID","sources":[{"kind":"column","ref":"S.INPUT::ID","path":"p"}],
                   "transform_logic":{"p":{"expression":"S.INPUT.ID"}}}]}
                """
                        .formatted(name));
    }

    @Test
    public void testStaleWriterReloadsCommittedBaselineAndBothInstancesConverge() throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        try (LineageServiceImpl a = store(repository);
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""))) {
            assertFalse(a.refreshIfChanged());
            wire(a.importFiles(List.of(file("x")), false));
            assertTrue(b.snapshot().documents().isEmpty());
            wire(b.importFiles(List.of(file("y")), false));
            assertEquals(Set.of("east:x", "east:y"), b.snapshot().documents().keySet());
            assertTrue(a.refreshIfChanged());
            assertEquals(b.snapshot().revision(), a.snapshot().revision());
            assertEquals(2, a.snapshot().documents().size());
            var oldSnapshot = a.snapshot();
            var oldOriginal = oldSnapshot.documents().get("east:x").original();
            wire(b.deleteDocuments(new LineageDocumentIds(List.of("east:x"))));
            a.scheduledRefresh();
            assertEquals(Set.of("east:y"), a.snapshot().documents().keySet());
            assertEquals(oldOriginal, oldSnapshot.documents().get("east:x").original());
            assertThrows(IllegalArgumentException.class, () -> wire(a.document("east:x", true)));
            assertFalse((Boolean) wire(a.clusterStatus()).get("stale"));
            WriteLease lease = repository.acquireWrite("other-writer", 120000);
            assertThrows(
                    IllegalStateException.class,
                    () -> wire(a.importFiles(List.of(file("blocked")), false)));
            repository.releaseWrite(lease);
        }
    }

    @Test
    public void testRefreshFailureKeepsTheSnapshotAndDoesNotExposeTheDatabaseError()
            throws Exception {
        LineageRepository repository =
                mock(
                        LineageRepository.class,
                        org.mockito.AdditionalAnswers.delegatesTo(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source(), "sqlite", "")));
        try (LineageServiceImpl store = store(repository)) {
            var snapshot = store.snapshot();
            doThrow(
                            new com.icbc.val.common.exception.LineageStorageException(
                                    "internal-connection-details"))
                    .when(repository)
                    .revision();
            store.scheduledRefresh();
            assertSame(snapshot, store.snapshot());
            String message = String.valueOf(wire(store.clusterStatus()).get("refreshError"));
            assertFalse(message.isBlank());
            assertFalse(message.contains("internal-connection-details"));
        }
    }

    @Test
    public void testFollowerReusesDocumentsAcrossPublicationsWhileLongReadKeepsItsOwnGraph()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageServiceImpl a =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""))) {
            a.importFiles(List.of(file("kept"), file("removed")), false);
            b.refreshIfChanged();
            var pinned = b.pinSnapshot();
            var retained = pinned.documents().get("east:kept");
            a.importFiles(List.of(file("added")), false);
            assertTrue(b.refreshIfChanged());
            assertSame(pinned, b.snapshot());
            a.deleteDocuments(new LineageDocumentIds(List.of("east:removed")));
            assertTrue(b.refreshIfChanged());
            assertSame(pinned, b.snapshot());
            assertEquals(Set.of("east:kept", "east:removed"), pinned.documents().keySet());
            b.unpinSnapshot();
            assertEquals(Set.of("east:kept", "east:added"), b.snapshot().documents().keySet());
            assertSame(retained, b.snapshot().documents().get("east:kept"));
            assertNotSame(pinned.raw(), b.snapshot().raw());
            assertEquals(a.snapshot().raw().stats(), b.snapshot().raw().stats());
            assertEquals(a.snapshot().mapped().stats(), b.snapshot().mapped().stats());
            assertFalse(b.refreshIfChanged());
        }
    }

    @Test
    public void testPartialReloadFailureKeepsTheCompletePreviousSnapshotAndCanRecover()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageServiceImpl a =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""))) {
            a.importFiles(List.of(file("a-kept")), false);
            b.refreshIfChanged();
            var previous = b.snapshot();
            a.importFiles(List.of(file("z-added")), false);
            byte[] bytes;
            try (Connection c = source.getConnection();
                    Statement sql = c.createStatement()) {
                try (ResultSet row =
                        sql.executeQuery(
                                "SELECT data FROM payloads WHERE key LIKE 'normalized:east:z-added:%'")) {
                    assertTrue(row.next());
                    bytes = row.getBytes(1);
                }
                sql.executeUpdate(
                        "UPDATE payloads SET data='invalid-json' WHERE key LIKE 'normalized:east:z-added:%'");
            }
            assertThrows(LineageStorageException.class, b::refreshIfChanged);
            assertSame(previous, b.snapshot());
            try (Connection c = source.getConnection();
                    var sql =
                            c.prepareStatement(
                                    "UPDATE payloads SET data=? WHERE key LIKE 'normalized:east:z-added:%'")) {
                sql.setBytes(1, bytes);
                sql.executeUpdate();
            }
            assertTrue(b.refreshIfChanged());
            assertSame(
                    previous.documents().get("east:a-kept"),
                    b.snapshot().documents().get("east:a-kept"));
            assertEquals(a.snapshot().raw().stats(), b.snapshot().raw().stats());
        }
    }

    @Test
    public void testCatalogRefreshReusesGraphsAndPinnedRequestNeverMixesPublications()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageServiceImpl a =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""))) {
            wire(a.importFiles(List.of(file("one")), false));
            b.refreshIfChanged();
            var pinned = b.pinSnapshot();
            var raw = pinned.raw();
            var projected = pinned.mapped().projectedGraph();
            Map<String, Object> patch =
                    Map.of(
                            "format_version",
                            1,
                            "names",
                            List.of(
                                    Map.of(
                                            "source_type",
                                            "east",
                                            "table_name_en",
                                            "ACCOUNT",
                                            "field_name_en",
                                            "ID",
                                            "table_name_cn",
                                            "账户",
                                            "field_name_cn",
                                            "账号")));
            String token = (String) wire(a.previewCatalog(patch)).get("previewToken");
            wire(a.publishCatalog(patch, token));
            b.refreshIfChanged();
            assertSame(pinned, b.snapshot());
            assertTrue((Boolean) wire(b.clusterStatus()).get("stale"));
            b.unpinSnapshot();
            assertSame(raw, b.snapshot().raw());
            assertSame(projected, b.snapshot().mapped().projectedGraph());
            assertEquals(
                    "账号",
                    b.snapshot().mapped().node("column:S.BD_ODS_ACCOUNT::ID").get("chinese_name"));
            Map<String, Object> mapping =
                    Map.of(
                            "format_version",
                            1,
                            "mappings",
                            List.of(Map.of("source", "S.INPUT", "target", "S.BD_ODS_ACCOUNT")));
            wire(
                    a.publishCatalog(
                            mapping, (String) wire(a.previewCatalog(mapping)).get("previewToken")));
            b.refreshIfChanged();
            assertSame(raw, b.snapshot().raw());
            assertNotSame(projected, b.snapshot().mapped().projectedGraph());
        }
    }

    @Test
    public void testChangedPublicationIsReloadedEvenWhenDatabaseRevisionGoesBackwards()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageServiceImpl store =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""))) {
            wire(store.importFiles(List.of(file("one")), false));
            try (Connection connection = source.getConnection();
                    Statement sql = connection.createStatement()) {
                sql.executeUpdate(
                        "UPDATE data_state SET revision=0,document_revision=0,publication_id='restored'");
            }
            assertTrue(store.refreshIfChanged());
            assertEquals(0, store.snapshot().revision().revision());
            assertEquals("restored", store.snapshot().revision().publicationId());
            assertEquals(1, store.snapshot().documents().size());
        }
    }

    @Test
    public void testLeaseLossAndReleaseFailuresNeverPermitAnOldWriterToCommit() throws Exception {
        LineageRepository repository = mock(LineageRepository.class);
        WriteLease lease = new WriteLease("owner", 1, 120000);
        when(repository.acquireWrite(anyString(), anyLong())).thenReturn(lease);
        when(repository.renewWrite(lease)).thenReturn(true);
        try (WriteSession session = new WriteSession(repository, "owner", 120000)) {
            session.renew();
            assertEquals("owner", session.operationId());
            assertEquals(lease, session.prepareCommit());
        }
        when(repository.renewWrite(lease)).thenReturn(false);
        try (WriteSession session = new WriteSession(repository, "owner", 120000)) {
            session.renew();
            assertThrows(IllegalStateException.class, session::prepareCommit);
        }
        when(repository.renewWrite(lease)).thenThrow(new IllegalStateException("disconnected"));
        doThrow(new IllegalStateException("release failed")).when(repository).releaseWrite(lease);
        try (WriteSession session = new WriteSession(repository, "owner", 120000)) {
            session.renew();
            assertThrows(IllegalStateException.class, session::prepareCommit);
        }
        assertTrue(
                new CommitUncertainException("operation", new RuntimeException())
                        .getMessage()
                        .contains("operation"));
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
