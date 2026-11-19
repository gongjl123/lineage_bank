package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.Derivation;

import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class ClusterPersistenceIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
    }

    private LineageStoredDocumentDO document(String id) throws Exception {
        LineageDocumentDO normalized =
                new LineageDocumentDO(
                        "1.0",
                        id,
                        "script.sql",
                        List.of(
                                new Derivation(
                                        "S.OUT::ID",
                                        List.of(LineageSource.column("S.IN::ID", "p")),
                                        Map.of(),
                                        Map.of())),
                        Map.of());
        return new LineageStoredDocumentDO(
                id,
                "east",
                id + ".json",
                id,
                new ObjectMapper().readTree("{\"id\":\"" + id + "\"}"),
                normalized,
                List.of(),
                Instant.now());
    }

    private DatabaseRevision write(
            LineageRepositoryImpl repository,
            WriteLease lease,
            DatabaseRevision expected,
            LineageStoredDocumentDO document) {
        return repository.replaceAll(
                List.of(document),
                new LineageGraph(List.of(document.normalized()), List.of()),
                ignored -> {},
                lease,
                expected);
    }

    @Test
    public void testSharedRecordsEnforceGlobalAdmissionVersionChecksAndReservationLimits()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl a =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        LineageRepositoryImpl b =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        LineageSharedRecordDO first =
                a.createSharedRecord(
                        "uploads",
                        "one",
                        Map.of("status", "uploading"),
                        true,
                        10,
                        new LineageSharedRecordLimitsDO(60000, 1, 20));
        assertTrue(first.expiresAt() > first.readAt());
        assertEquals(first.data(), b.sharedRecord("uploads", "one").data());
        assertThrows(
                IllegalStateException.class,
                () ->
                        b.createSharedRecord(
                                "uploads",
                                "two",
                                Map.of(),
                                true,
                                1,
                                new LineageSharedRecordLimitsDO(60000, 1, 20)));
        LineageSharedRecordDO changed =
                b.updateSharedRecord(first, Map.of("status", "processing"), true, 8, 60000);
        assertThrows(
                IllegalStateException.class,
                () -> a.updateSharedRecord(first, Map.of(), true, 8, 60000));
        assertThrows(
                IllegalStateException.class,
                () -> a.updateSharedRecord(changed, Map.of(), true, 9, 60000));
        LineageSharedRecordDO terminal =
                a.updateSharedRecord(changed, Map.of("status", "succeeded"), false, 0, 60000);
        assertThrows(
                IllegalStateException.class,
                () -> b.updateSharedRecord(terminal, Map.of(), true, 0, 60000));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.executeUpdate(
                    "UPDATE shared_records SET expires_at=1 WHERE kind='uploads' AND id='one'");
        }
        assertEquals("one", b.expiredSharedRecords("uploads", 10).get(0).id());
        assertThrows(IllegalArgumentException.class, () -> b.expiredSharedRecords("uploads", 101));
        b.createSharedRecord(
                "uploads", "two", Map.of(), true, 20, new LineageSharedRecordLimitsDO(0, 1, 20));
        assertEquals(1, a.sharedRecords("uploads", true, 10).size());
        assertEquals(2, a.sharedRecords("uploads", false, 10).size());
        assertFalse(a.deleteSharedRecord(first));
        assertTrue(a.deleteSharedRecord(terminal));
        assertNull(a.sharedRecord("uploads", "one"));
        assertThrows(IllegalArgumentException.class, () -> a.sharedRecord("unknown", "one"));
        assertThrows(IllegalArgumentException.class, () -> a.sharedRecords("uploads", true, 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        a.createSharedRecord(
                                "uploads",
                                "bad/path",
                                Map.of(),
                                true,
                                0,
                                new LineageSharedRecordLimitsDO(0, 0, 0)));
    }

    @Test
    public void testProductionStartupChecksSchemaWithoutPerformingMigrations() throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl initialized =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        DatabaseRevision baseline = initialized.revision();
        LineageRepositoryImpl checked =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "", new ObjectMapper().findAndRegisterModules(), false);
        assertEquals(baseline, checked.revision());
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.executeUpdate("UPDATE schema_version SET version=8");
        }
        assertThrows(
                LineageStorageException.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source,
                                "sqlite",
                                "",
                                new ObjectMapper().findAndRegisterModules(),
                                false));
        assertThrows(
                LineageStorageException.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement();
                ResultSet rows = sql.executeQuery("SELECT version FROM schema_version")) {
            assertTrue(rows.next());
            assertEquals(8, rows.getInt(1));
        }
    }

    @Test
    public void testFencesExpiredWritersRejectsStaleBaselinesAndPublishesAtomically()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl a =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        LineageRepositoryImpl b =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        DatabaseRevision initial = a.revision();
        assertNull(a.committedRevision("missing"));
        assertEquals(initial, a.loadState(false).revision());
        assertTrue(a.loadState(true).documents().isEmpty());
        WriteLease first = a.acquireWrite("first", 120000);
        assertTrue(a.renewWrite(first));
        assertThrows(IllegalStateException.class, () -> b.acquireWrite("other", 120000));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.executeUpdate("UPDATE write_coordination SET lease_until=0");
        }
        WriteLease second = b.acquireWrite("second", 120000);
        assertTrue(second.fencingToken() > first.fencingToken());
        assertFalse(a.renewWrite(first));
        LineageStoredDocumentDO input = document("new");
        assertThrows(IllegalStateException.class, () -> write(a, first, initial, input));
        a.releaseWrite(first);
        assertThrows(IllegalStateException.class, () -> a.acquireWrite("still-blocked", 120000));
        DatabaseRevision published = write(b, second, initial, input);
        assertEquals(1, published.revision());
        assertEquals(1, published.documentRevision());
        assertEquals(initial.epoch(), published.epoch());
        assertNotEquals(initial.publicationId(), published.publicationId());
        assertEquals(published, a.committedRevision("second"));
        assertEquals(published, a.loadState(true).revision());
        assertEquals("new", a.loadState(true).documents().get(0).id());
        b.releaseWrite(second);
        WriteLease third = a.acquireWrite("third", 120000);
        assertThrows(IllegalStateException.class, () -> write(a, third, initial, input));
        assertEquals(published, b.revision());
        assertNull(b.committedRevision("third"));
        assertEquals(published, a.recordUnchanged(third, published));
        assertEquals(published, b.committedRevision("third"));
        assertEquals(published, b.revision());
        a.releaseWrite(third);
        assertThrows(IllegalArgumentException.class, () -> a.acquireWrite("", 1000));
        assertThrows(IllegalArgumentException.class, () -> a.acquireWrite("bad", 0));
    }

    @Test
    public void testLoadsCatalogAndPublicationFromOneRevisionAndRollsBackBothOnFailure()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        CatalogBundle empty = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        CatalogBundle next =
                empty.merge(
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
                                                "编号")),
                                "mappings",
                                List.of(Map.of("source", "S.SRC", "target", "S.ACCOUNT"))));
        WriteLease lease = repository.acquireWrite("catalog", 120000);
        DatabaseRevision published =
                repository.publishCatalog(next, "update", lease, repository.revision());
        repository.releaseWrite(lease);
        LoadedState loaded = repository.loadState(false);
        assertEquals(published, loaded.revision());
        assertEquals(0, published.documentRevision());
        assertEquals(1, published.catalogVersion());
        assertEquals(next.content(), loaded.catalog().content());
        assertEquals("database", loaded.catalog().dictionary().summary().get("storage_source"));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.execute(
                    "CREATE TRIGGER fail_publication BEFORE INSERT ON operation_publications "
                            + "BEGIN SELECT RAISE(ABORT,'late failure'); END");
        }
        WriteLease failed = repository.acquireWrite("failed", 120000);
        LineageStoredDocumentDO input = document("failed");
        assertThrows(
                LineageStorageException.class, () -> write(repository, failed, published, input));
        repository.releaseWrite(failed);
        assertEquals(published, repository.revision());
        assertTrue(repository.loadDocuments().isEmpty());
        assertNull(repository.committedRevision("failed"));
    }

    @Test
    public void testConsistentReaderDoesNotMixPayloadsFromAnotherPublication() throws Exception {
        consistentReaderDoesNotMixPayloads(false);
    }

    @Test
    public void testConsistentReaderReusesOnlyDocumentsFromItsOwnTransaction() throws Exception {
        consistentReaderDoesNotMixPayloads(true);
    }

    private void consistentReaderDoesNotMixPayloads(boolean reuse) throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl writer =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
        }
        LineageStoredDocumentDO before = document("before");
LineageStoredDocumentDO after = document("after");

        WriteLease first = writer.acquireWrite("before", 120000);
        DatabaseRevision old = write(writer, first, writer.revision(), before);
        writer.releaseWrite(first);
        LoadedState baseline = writer.loadState(true);
        Map<String, LineageStoredDocumentDO> previous =
                Map.of("before", baseline.documents().get(0));
        AtomicBoolean intercept = new AtomicBoolean(true);
        DataSource racing =
                new DelegatingDataSource(source) {
                    @Override
                    public Connection getConnection() throws SQLException {
                        Connection connection = super.getConnection();
                        return (Connection)
                                Proxy.newProxyInstance(
                                        Connection.class.getClassLoader(),
                                        new Class<?>[] {Connection.class},
                                        (proxy, method, args) -> {
                                            if ("prepareStatement".equals(method.getName())
                                                    && args[0] instanceof String sql
                                                    && sql.startsWith(
                                                            "SELECT id,line,filename,hash,original_key")
                                                    && intercept.compareAndSet(true, false)) {
                                                WriteLease lease =
                                                        writer.acquireWrite("after", 120000);
                                                write(writer, lease, writer.revision(), after);
                                                writer.releaseWrite(lease);
                                            }
                                            try {
                                                return method.invoke(connection, args);
                                            } catch (InvocationTargetException error) {
                                                throw error.getCause();
                                            }
                                        });
                    }
                };
        LineageRepositoryImpl reader =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        racing, "sqlite", "");
        LoadedState snapshot =
                reuse ? reader.loadState(true, old, previous) : reader.loadState(true);
        assertEquals(old, snapshot.revision());
        assertEquals("before", snapshot.documents().get(0).id());
        if (reuse) {
            assertSame(baseline.documents().get(0), snapshot.documents().get(0));
        }
        assertEquals("after", reader.loadState(true).documents().get(0).id());
    }
}
