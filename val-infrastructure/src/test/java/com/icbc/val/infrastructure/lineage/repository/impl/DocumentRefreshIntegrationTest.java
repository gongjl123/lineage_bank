package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.sqlite.SQLiteDataSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class DocumentRefreshIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final AtomicInteger payloadReads = new AtomicInteger();

    @Test
    public void testReadsOnlyChangedPayloadsAndDropsDeletedDocuments() throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository = repository(source)) {
            var a = document("a", "1", "FSIS");
            var b = document("b", "1", "FSIS");
            publish(repository, List.of(a, b, document("c", "1", "FSIS")));
            LoadedState before = repository.loadState(true);
            Map<String, LineageStoredDocumentDO> old = documents(before);
            publish(repository, List.of(a, document("b", "2", "FSIS"), document("d", "1", "FSIS")));
            payloadReads.set(0);
            LoadedState after = repository.loadState(true, before.revision(), old);
            Map<String, LineageStoredDocumentDO> current = documents(after);
            assertEquals(Set.of("a", "b", "d"), current.keySet());
            assertSame(old.get("a"), current.get("a"));
            assertNotSame(old.get("b"), current.get("b"));
            assertEquals("2", current.get("b").hash());
            assertEquals(
                    4, payloadReads.get()); // Two payloads per changed/new document, none for a.
            assertEquals("1", old.get("b").hash());
            assertTrue(old.containsKey("c"));

            payloadReads.set(0);
            LoadedState repeated = repository.loadState(true, after.revision(), current);
            for (var item : repeated.documents()) {
                assertSame(current.get(item.id()), item);
            }
            assertEquals(0, payloadReads.get());
            assertTrue(
                    repository.loadState(false, after.revision(), current).documents().isEmpty());
            assertEquals(0, payloadReads.get());
        }
    }

    @Test
    public void testUnchangedHashDoesNotHideOwnershipOrHeaderChanges() throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository = repository(source)) {
            publish(repository, List.of(document("a", "same", "FSIS")));
            LoadedState before = repository.loadState(true);
            // Deliberately keep the original hash and timestamp: ownership still invalidates reuse.
            publish(repository, List.of(document("a", "same", "OTHER")));
            payloadReads.set(0);
            LoadedState after = repository.loadState(true, before.revision(), documents(before));
            assertNotSame(before.documents().get(0), after.documents().get(0));
            assertEquals(
                    "OTHER", after.documents().get(0).normalized().metadata().get("application"));
            assertEquals(2, payloadReads.get());
            for (String assignment :
                    List.of(
                            "filename='renamed.json'",
                            "line='other'",
                            "updated_at='2026-10-31 12:00:00'",
                            "import_schema='OTHER_SCHEMA'",
                            "identity_version=3")) {
                LoadedState baseline = after;
                try (Connection c = source.getConnection();
                        var sql = c.createStatement()) {
                    sql.executeUpdate("UPDATE documents SET " + assignment);
                    sql.executeUpdate(
                            "UPDATE data_state SET revision=revision+1,document_revision=document_revision+1");
                }
                payloadReads.set(0);
                after = repository.loadState(true, baseline.revision(), documents(baseline));
                assertNotSame(assignment, baseline.documents().get(0), after.documents().get(0));
                assertEquals(assignment, 2, payloadReads.get());
            }
        }
    }

    @Test
    public void testRestoreOrChangedEpochDisablesReuseEvenForIdenticalRows() throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository = repository(source)) {
            publish(repository, List.of(document("a", "1", "FSIS")));
            LoadedState baseline = repository.loadState(true);
            var version = baseline.revision();
            for (DatabaseRevision previous :
                    List.of(
                            new DatabaseRevision(
                                    "another-epoch",
                                    version.revision(),
                                    version.documentRevision(),
                                    0,
                                    version.publicationId()),
                            new DatabaseRevision(
                                    version.epoch(),
                                    version.revision() + 1,
                                    version.documentRevision(),
                                    0,
                                    version.publicationId()),
                            new DatabaseRevision(
                                    version.epoch(),
                                    version.revision(),
                                    version.documentRevision() + 1,
                                    0,
                                    version.publicationId()),
                            new DatabaseRevision(
                                    version.epoch(),
                                    version.revision(),
                                    version.documentRevision(),
                                    version.catalogVersion(),
                                    "other-publication"))) {
                payloadReads.set(0);
                LoadedState after = repository.loadState(true, previous, documents(baseline));
                assertNotSame(baseline.documents().get(0), after.documents().get(0));
                assertEquals(2, payloadReads.get());
                assertEquals(baseline.documents(), after.documents());
            }
        }
    }

    @Test
    public void testChangedIssuesAndPayloadReferencesAreReloaded() throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository = repository(source)) {
            var item = document("a", "1", "FSIS");
            publish(repository, List.of(item));
            LoadedState baseline = repository.loadState(true);
            var issue = LineageIssue.of("CHECK", "new issue", "a", "", LineageIssue.Severity.INFO);
            publish(
                    repository,
                    List.of(
                            new LineageStoredDocumentDO(
                                    item.id(),
                                    item.line(),
                                    item.filename(),
                                    item.hash(),
                                    item.original(),
                                    item.normalized(),
                                    List.of(issue),
                                    item.updatedAt())));
            payloadReads.set(0);
            LoadedState after =
                    repository.loadState(true, baseline.revision(), documents(baseline));
            assertEquals(List.of(issue), after.documents().get(0).issues());
            assertEquals(2, payloadReads.get());
            try (Connection c = source.getConnection();
                    var sql = c.createStatement()) {
                sql.executeUpdate(
                        "INSERT INTO payloads(key,data) SELECT 'alternate-original',data FROM payloads WHERE key='original:a:1'");
                sql.executeUpdate("UPDATE documents SET original_key='alternate-original'");
                sql.executeUpdate(
                        "UPDATE data_state SET revision=revision+1,document_revision=document_revision+1");
            }
            payloadReads.set(0);
            LoadedState finalState = repository.loadState(true, after.revision(), documents(after));
            assertNotSame(after.documents().get(0), finalState.documents().get(0));
            assertEquals(2, payloadReads.get());
        }
    }

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
    }

    private LineageRepositoryImpl repository(SQLiteDataSource source) {
        var counted =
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
                                                    && sql.startsWith("SELECT data FROM")) {
                                                payloadReads.incrementAndGet();
                                            }
                                            try {
                                                return method.invoke(connection, args);
                                            } catch (InvocationTargetException error) {
                                                throw error.getCause();
                                            }
                                        });
                    }
                };
        return com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                counted, "sqlite", "");
    }

    private LineageStoredDocumentDO document(String id, String hash, String application)
            throws Exception {
        var normalized =
                new LineageDocumentDO(
                        "1.0",
                        id,
                        "test.sql",
                        List.of(
                                new Derivation(
                                        "S.T::ID",
                                        List.of(LineageSource.column("S.INPUT::ID", "p")),
                                        Map.of(),
                                        Map.of())),
                        Map.of(
                                "application",
                                application,
                                "import_schema",
                                "S",
                                "identity_version",
                                2));
        return new LineageStoredDocumentDO(
                id,
                "scope",
                id + ".json",
                hash,
                json.readTree("{\"value\":\"" + hash + "\"}"),
                normalized,
                List.of(),
                Instant.parse("2026-10-31T00:00:00Z"));
    }

    private void publish(
            LineageRepositoryImpl repository, List<LineageStoredDocumentDO> documents) {
        repository.replaceAll(
                documents,
                new LineageGraph(
                        documents.stream().map(LineageStoredDocumentDO::normalized).toList(),
                        List.of()));
    }

    private Map<String, LineageStoredDocumentDO> documents(LoadedState state) {
        return state.documents().stream()
                .collect(Collectors.toMap(LineageStoredDocumentDO::id, item -> item));
    }
}
