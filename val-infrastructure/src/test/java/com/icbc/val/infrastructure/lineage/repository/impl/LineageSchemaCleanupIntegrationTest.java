package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.util.Set;
import java.util.TreeSet;
import static org.junit.Assert.*;

public class LineageSchemaCleanupIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testFreshStorageContainsCoreAndImportHistoryTables()
            throws Exception {
        var source = source();
        try (var repository = LineageLocalStorage.open(source, "sqlite", "")) {
            assertEquals(LineageRepository.SCHEMA_VERSION, repository.schemaVersion());
            assertEquals(
                    Set.of(
                            "schema_version",
                            "payloads",
                            "documents",
                            "entities",
                            "derivations",
                            "relations",
                            "issues",
                            "fsis_table_mappings",
                            "catalog_releases",
                            "data_state",
                            "write_coordination",
                            "operation_publications",
                            "shared_record_locks",
                            "shared_records",
                            "upload_contents",
                            "import_batch",
                            "import_original",
                            "import_file",
                            "import_move"),
                    tables(source));
        }
    }

    @Test
    public void testOldDatabaseRequiresExplicitMigrationAndFailedInitializationLeavesItUntouched()
            throws Exception {
        var source = source();
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE schema_version(version INTEGER PRIMARY KEY)");
            sql.execute("INSERT INTO schema_version VALUES(10)");
            sql.execute("CREATE TABLE documents(id TEXT PRIMARY KEY,normalized_key TEXT)");
            sql.execute("CREATE TABLE name_dictionary(value TEXT)");
            sql.execute("INSERT INTO name_dictionary VALUES('legacy-value')");
        }
        var before = tables(source);
        var failure =
                assertThrows(
                        LineageStorageException.class,
                        () -> LineageLocalStorage.open(source, "sqlite", ""));
        assertTrue(failure.getMessage().contains("migration is required"));
        assertEquals(before, tables(source));
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows =
                        sql.executeQuery(
                                "SELECT version,value FROM schema_version CROSS JOIN name_dictionary")) {
            assertTrue(rows.next());
            assertEquals(10, rows.getInt(1));
            assertEquals("legacy-value", rows.getString(2));
        }
    }

    @Test
    public void testAmbiguousSchemaVersionsAreRejectedWithoutCreatingOtherTables()
            throws Exception {
        var source = source();
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE schema_version(version INTEGER PRIMARY KEY)");
            sql.execute("INSERT INTO schema_version VALUES(10),(11)");
        }
        assertThrows(
                LineageStorageException.class,
                () -> LineageLocalStorage.open(source, "sqlite", ""));
        assertEquals(Set.of("schema_version"), tables(source));
    }

    private SQLiteDataSource source() throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        return source;
    }

    private Set<String> tables(SQLiteDataSource source) throws Exception {
        Set<String> names = new TreeSet<>();
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows =
                        sql.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) {
                names.add(rows.getString(1));
            }
        }
        return names;
    }
}
