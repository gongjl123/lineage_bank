package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.Derivation;

import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLRecoverableException;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class LineageRepositoryImplIntegrationTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testLoadsCurrentMappingsFromTableForPublicationWithoutAnInitialSnapshot()
            throws Exception {
        SQLiteDataSource source = dataSource(temporary.newFile("sql-mappings.sqlite3").toPath());
        try (var repository =
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", "");
                var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.executeUpdate(
                    "INSERT INTO fsis_table_mappings VALUES('S.A','BUS.A','[\"fixture\"]')");
            var initial = repository.revision();
            var input =
                    repository.loadForPublication(
                            initial,
                            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO
                                    .defaults());
            assertEquals("BUS.A", input.state().catalog().mapper().mappedTable("S.A"));
            assertEquals(List.of("fixture"), input.state().catalog().mapper().sheets("S.A"));
            assertEquals(initial, repository.revision());
            assertEquals(0, count(source, "catalog_releases"));

            repository.initializeCatalog(input.state().catalog());
            sql.executeUpdate(
                    "UPDATE fsis_table_mappings SET target_table='BUS.NEW' WHERE source_table='S.A'");
            assertEquals(
                    "BUS.NEW", repository.loadState(false).catalog().mapper().mappedTable("S.A"));
            assertEquals(
                    "BUS.NEW",
                    repository.loadTableNameMapper(TableNameMapper::empty).mappedTable("S.A"));
            var settings = input.state().catalog().mapper();
            var current = repository.revision();
            sql.executeUpdate("DELETE FROM catalog_releases");
            assertEquals(
                    "BUS.NEW",
                    repository.loadTableNameMapper(current, settings).mappedTable("S.A"));
            assertThrows(
                    com.icbc.val.domain.model.lineage.exception.LineageReadVersionException.class,
                    () -> repository.loadTableNameMapper(initial, settings));
        }
    }

    @Test
    public void testCommitsMultipleBatchesWithForeignKeysAndRollsBackAlreadyExecutedBatches()
            throws Exception {
        SQLiteDataSource source = dataSource(temporary.newFile("batches.sqlite3").toPath());
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        List<LineageStoredDocumentDO> stored = new ArrayList<>();
        List<LineageDocumentDO> documents = new ArrayList<>();
        List<LineageIssue> issues = new ArrayList<>();
        for (int index = 0; index < 601; index++) {
            String id = String.format("doc-%04d", index);
            LineageDocumentDO document =
                    document(id, "T.T" + index + "::ID", "S.S" + index + "::ID");
            LineageIssue issue =
                    LineageIssue.of("CHECK", "check", id, "", LineageIssue.Severity.INFO);
            documents.add(document);
            issues.add(issue);
            stored.add(
                    new LineageStoredDocumentDO(
                            id,
                            "east",
                            id + ".json",
                            "hash",
                            json.readTree("{}"),
                            document,
                            List.of(issue),
                            Instant.now()));
        }
        LineageGraph graph = new LineageGraph(documents, issues);
        repository.replaceAll(stored, graph);
        assertEquals(601, repository.loadDocuments().size());
        assertEquals(1202, count(source, "payloads"));
        assertEquals(601, count(source, "relations"));
        assertEquals(2404, count(source, "entities"));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            try (ResultSet violations = sql.executeQuery("PRAGMA foreign_key_check")) {
                assertFalse(violations.next());
            }
            sql.execute(
                    "CREATE TRIGGER fail_late BEFORE INSERT ON documents WHEN NEW.id='doc-0550' "
                            + "BEGIN SELECT RAISE(ABORT,'failure after first 500 documents'); END");
        }
        assertThrows(LineageStorageException.class, () -> repository.replaceAll(stored, graph));
        assertEquals(601, repository.loadDocuments().size());
        assertEquals(1202, count(source, "payloads"));
        assertEquals(601, count(source, "relations"));
        assertEquals(1, count(source, "operation_publications"));
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement()) {
            sql.execute("DROP TRIGGER fail_late");
        }
        assertThrows(
                AssertionError.class,
                () ->
                        repository.replaceAll(
                                stored,
                                graph,
                                progress -> {
                                    if ("committing".equals(progress.phase())) {
                                        throw new AssertionError("before commit");
                                    }
                                }));
        assertEquals(601, count(source, "documents"));
        assertEquals(1, count(source, "operation_publications"));
        repository.close();
    }

    @Test
    public void testPersistsDocumentsProjectionAndCatalogWithoutRetiredTables() throws Exception {
        Path database = temporary.newFile("lineage.sqlite3").toPath();
        SQLiteDataSource dataSource = dataSource(database);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        TableNameMapper mapper =
                new TableNameMapper(
                        Map.of("SRC.A", "BUS.B"),
                        Map.of("SRC.A", List.of("mapping")),
                        "mapping.xlsx",
                        "sha",
                        "seed",
                        null);
        NameDictionary dictionary =
                new NameDictionary(
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "JGXXB",
                                        "table_name_cn",
                                        "机构表",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "编号",
                                        "source_file",
                                        "names.json",
                                        "source_locations",
                                        List.of("row:1"))),
                        List.of(Map.of("file", "names.json")),
                        "seed",
                        null);

        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        dataSource, "sqlite", "", json);
        assertEquals(
                com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION,
                repository.schemaVersion());
        assertEquals("sqlite", repository.backend());
        assertEquals("BUS.B", repository.loadTableNameMapper(() -> mapper).mappedTable("SRC.A"));
        assertEquals(1, repository.loadNameDictionary(() -> dictionary).entries().size());
        repository.initializeCatalog(
                new com.icbc.val.domain.model.lineage.catalog.CatalogBundle(mapper, dictionary));

        LineageDocumentDO document = document("east:sample", "S.B::X", "S.A::X");
        LineageIssue issue =
                LineageIssue.of(
                        "NOTICE",
                        "message",
                        document.datasetId(),
                        "location",
                        LineageIssue.Severity.INFO);
        LineageGraph graph = new LineageGraph(List.of(document), List.of(issue));
        LineageStoredDocumentDO stored =
                new LineageStoredDocumentDO(
                        document.datasetId(),
                        "east",
                        "sample.json",
                        "hash",
                        json.readTree("{\"schema_version\":\"1.0\"}"),
                        document,
                        List.of(issue),
                        Instant.now());
        repository.replaceAll(List.of(stored), graph);
        List<LineageStoredDocumentDO> loaded = repository.loadDocuments();
        assertEquals(1, loaded.size());
        assertEquals(document, loaded.get(0).normalized());
        assertEquals("NOTICE", loaded.get(0).issues().get(0).code());
        assertEquals(1, count(dataSource, "relations"));
        assertEquals(1, count(dataSource, "derivations"));
        assertTrue(count(dataSource, "entities") >= 4);
        assertThrows(LineageStorageException.class, () -> repository.replaceAll(List.of(), graph));
        assertEquals(1, repository.loadDocuments().size());
        assertThrows(
                AssertionError.class,
                () ->
                        repository.replaceAll(
                                List.of(stored),
                                graph,
                                progress -> {
                                    if ("正在写入文档".equals(progress.message())) {
                                        throw new AssertionError(
                                                "simulated worker failure after DELETE");
                                    }
                                }));
        assertEquals(1, repository.loadDocuments().size());
        assertEquals(1, count(dataSource, "relations"));
        assertEquals(1, count(dataSource, "operation_publications"));
        repository.close();

        // Simulate an existing Java schema-7 database created before the parent FK index.
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP INDEX idx_entities_parent_id");
            try (ResultSet plan =
                    statement.executeQuery(
                            "EXPLAIN QUERY PLAN SELECT id FROM entities WHERE parent_id='table:S.B'")) {
                assertTrue(plan.next());
                assertTrue(plan.getString("detail").contains("SCAN"));
            }
        }
        LineageRepositoryImpl reopened =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        dataSource(database), "sqlite", "ignored");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            try (ResultSet plan =
                    statement.executeQuery(
                            "EXPLAIN QUERY PLAN SELECT id FROM entities WHERE parent_id='table:S.B'")) {
                assertTrue(plan.next());
                assertTrue(plan.getString("detail").contains("USING INDEX idx_entities_parent_id"));
            }
            try (ResultSet violations = statement.executeQuery("PRAGMA foreign_key_check")) {
                assertFalse(violations.next());
            }
        }
        assertEquals(
                "BUS.B", reopened.loadTableNameMapper(TableNameMapper::empty).mappedTable("SRC.A"));
        assertEquals(
                "编号",
                reopened.loadNameDictionary(NameDictionary::empty)
                        .entries()
                        .get(0)
                        .get("field_name_cn"));
        assertEquals(1, reopened.loadDocuments().size());

        LineageDocumentDO replacement = document("east:sample", "S.B::X", "S.NEW::X");
        LineageStoredDocumentDO updated =
                new LineageStoredDocumentDO(
                        replacement.datasetId(),
                        "east",
                        "sample.json",
                        "new-hash",
                        json.readTree("{}"),
                        replacement,
                        List.of(),
                        Instant.now());
        reopened.replaceAll(List.of(updated), new LineageGraph(List.of(replacement), List.of()));
        assertEquals("new-hash", reopened.loadDocuments().get(0).hash());
        assertEquals(2, count(dataSource(database), "operation_publications"));
        reopened.close();
    }

    @Test
    public void testValidatesBackendSchemaAndMissingPayloads() throws Exception {
        SQLiteDataSource dataSource = dataSource(temporary.newFile("errors.sqlite3").toPath());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                dataSource, "unknown", "lineage"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                dataSource, "gaussdb", "bad-name"));
        LineageStorageException exception = new LineageStorageException("message");
        assertEquals("message", exception.getMessage());
        assertFalse(exception.getMessage().isBlank());
    }

    @Test
    public void testCorruptOriginalPayloadIsRejectedOnBothReloadPaths() throws Exception {
        SQLiteDataSource source =
                dataSource(temporary.newFile("corrupt-original.sqlite3").toPath());
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        try (LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "", json)) {
            LineageDocumentDO document = document("east:original", "S.B::X", "S.A::X");
            LineageStoredDocumentDO stored =
                    new LineageStoredDocumentDO(
                            document.datasetId(),
                            "east",
                            "original.json",
                            "hash",
                            json.readTree("{\"schema_version\":\"1.0\"}"),
                            document,
                            List.of(),
                            Instant.EPOCH);
            repository.replaceAll(List.of(stored), new LineageGraph(List.of(document), List.of()));
            try (Connection connection = source.getConnection();
                    java.sql.PreparedStatement sql =
                            connection.prepareStatement(
                                    "UPDATE payloads SET data=? WHERE key=(SELECT original_key FROM documents LIMIT 1)")) {
                sql.setBytes(
                        1, "{\"unfinished\":".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                assertEquals(1, sql.executeUpdate());
            }
            assertThrows(LineageStorageException.class, repository::loadDocuments);
            assertThrows(LineageStorageException.class, () -> repository.loadState(true));
            assertEquals(
                    com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION,
                    repository.schemaVersion());
        }
    }

    @Test
    public void testRejectsPythonVersionSevenLayoutWithMigrationGuidance() throws Exception {
        SQLiteDataSource dataSource = dataSource(temporary.newFile("python-v6.sqlite3").toPath());
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(
                    "CREATE TABLE schema_version(version INTEGER PRIMARY KEY, created_at TEXT)");
            statement.execute("INSERT INTO schema_version(version) VALUES (7)");
            statement.execute("CREATE TABLE payloads(key TEXT PRIMARY KEY,data BLOB NOT NULL)");
            statement.execute(
                    "CREATE TABLE documents(id TEXT PRIMARY KEY,line TEXT NOT NULL,filename TEXT NOT NULL,"
                            + "hash TEXT NOT NULL,script_name TEXT NOT NULL,original_key TEXT NOT NULL,graph_data BLOB NOT NULL,"
                            + "issues BLOB NOT NULL,updated_at TEXT)");
            statement.execute(
                    "CREATE TABLE import_batches(id INTEGER PRIMARY KEY,changed INTEGER,unchanged INTEGER,"
                            + "documents INTEGER,elapsed_seconds REAL,created_at TEXT)");
        }
        LineageStorageException exception =
                assertThrows(
                        LineageStorageException.class,
                        () ->
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        dataSource, "sqlite", ""));
        assertTrue(exception.getMessage().contains("Python V6"));
    }

    @Test
    public void testRetriesDocumentReadOnceAfterConnectionLoss() throws Exception {
        SQLiteDataSource sqlite = dataSource(temporary.newFile("retry.sqlite3").toPath());
        AtomicInteger reads = new AtomicInteger();
        DataSource flaky = failOnceOnDocumentRead(sqlite, "08006", reads);
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        flaky, "sqlite", "");

        assertTrue(repository.loadDocuments().isEmpty());
        assertEquals(2, reads.get());
        repository.close();
    }

    @Test
    public void testDoesNotRetryDocumentReadForNonConnectionSqlError() throws Exception {
        SQLiteDataSource sqlite = dataSource(temporary.newFile("non-retry.sqlite3").toPath());
        AtomicInteger reads = new AtomicInteger();
        DataSource flaky = failOnceOnDocumentRead(sqlite, "23505", reads);
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        flaky, "sqlite", "");

        assertThrows(LineageStorageException.class, repository::loadDocuments);
        assertEquals(1, reads.get());
        repository.close();
    }

    @Test
    public void testStopsAfterOneRetryWhenConnectionRemainsUnavailable() throws Exception {
        SQLiteDataSource sqlite =
                dataSource(temporary.newFile("persistent-failure.sqlite3").toPath());
        AtomicInteger reads = new AtomicInteger();
        DataSource flaky = failDocumentReads(sqlite, "08006", reads, new AtomicInteger(2));
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        flaky, "sqlite", "");

        assertThrows(LineageStorageException.class, repository::loadDocuments);
        assertEquals(2, reads.get());
        repository.close();
    }

    private SQLiteDataSource dataSource(Path path) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + path.toAbsolutePath());
        return dataSource;
    }

    private DataSource failOnceOnDocumentRead(
            DataSource delegate, String sqlState, AtomicInteger reads) {
        return failDocumentReads(delegate, sqlState, reads, new AtomicInteger(1));
    }

    private DataSource failDocumentReads(
            DataSource delegate,
            String sqlState,
            AtomicInteger reads,
            AtomicInteger remainingFailures) {
        return new DelegatingDataSource(delegate) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection connection = super.getConnection();
                return (Connection)
                        Proxy.newProxyInstance(
                                Connection.class.getClassLoader(),
                                new Class<?>[] {Connection.class},
                                (proxy, method, args) -> {
                                    Object value = invoke(connection, method, args);
                                    if (!"prepareStatement".equals(method.getName()) || args == null || args.length == 0) {
                                        return value;
                                    }
                                    if (!(args[0] instanceof String sql)
                                            || !sql.stripLeading().startsWith("SELECT id,line,filename,hash,original_key")) {
                                        return value;
                                    }
                                    PreparedStatement statement = (PreparedStatement) value;
                                    return Proxy.newProxyInstance(
                                            PreparedStatement.class.getClassLoader(),
                                            new Class<?>[] {PreparedStatement.class},
                                            (statementProxy, statementMethod, statementArgs) -> {
                                                if ("executeQuery".equals(statementMethod.getName())
                                                        || "execute".equals(statementMethod.getName())) {
                                                    reads.incrementAndGet();
                                                    if (remainingFailures.getAndUpdate(
                                                                    count -> Math.max(0, count - 1))
                                                            > 0) {
                                                        if (sqlState.startsWith("08")) {
                                                            throw new SQLRecoverableException(
                                                                    "connection lost", sqlState);
                                                        }
                                                        throw new SQLException(
                                                                "query failed", sqlState);
                                                    }
                                                }
                                                return invoke(
                                                        statement, statementMethod, statementArgs);
                                            });
                                });
            }
        };
    }

    private Object invoke(Object target, java.lang.reflect.Method method, Object[] args)
            throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }

    private int count(SQLiteDataSource dataSource, String table) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM \"" + table + "\"")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private LineageDocumentDO document(String id, String target, String source) {
        Derivation derivation =
                new Derivation(
                        target,
                        List.of(LineageSource.column(source, "path")),
                        Map.of("path", Map.of("expression", "S.X")),
                        Map.of());
        return new LineageDocumentDO(
                "1.0", id, "sample.sql", List.of(derivation), Map.of("business_line", "east"));
    }
}
