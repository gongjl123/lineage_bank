package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;

import static org.junit.Assert.*;

public class SharedSchemaIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static class TrackedDataSource extends SQLiteDataSource implements AutoCloseable {
        boolean closed;

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    public void testPrefixedStorageDoesNotReadReplaceOrCloseTheHostStorage() throws Exception {
        TrackedDataSource data = new TrackedDataSource();
        data.setUrl("jdbc:sqlite:" + temporary.newFile("host.sqlite3"));
        try (var connection = data.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE documents(id TEXT PRIMARY KEY,host_value TEXT)");
            sql.execute("INSERT INTO documents VALUES('original','unchanged')");
            sql.execute("CREATE TABLE schema_version(version INTEGER)");
            sql.execute("INSERT INTO schema_version VALUES(123)");
        }
        var repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        data, "sqlite", "shared", new ObjectMapper(), true, "lineage_", false);
        assertEquals(
                com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION,
                repository.schemaVersion());
        assertTrue(repository.loadState(true).documents().isEmpty());
        var expected = repository.revision();
        var lease = repository.acquireWrite("isolated-operation", 120000);
        assertEquals(expected, repository.recordUnchanged(lease, expected));
        assertEquals(expected, repository.committedRevision("isolated-operation"));
        repository.releaseWrite(lease);
        repository.close();
        assertFalse(data.closed);
        try (var connection = data.getConnection();
                var sql = connection.createStatement()) {
            try (var rows =
                    sql.executeQuery("SELECT host_value FROM documents WHERE id='original'")) {
                assertTrue(rows.next());
                assertEquals("unchanged", rows.getString(1));
            }
            try (var rows = sql.executeQuery("SELECT version FROM schema_version")) {
                assertTrue(rows.next());
                assertEquals(123, rows.getInt(1));
            }
            try (var rows =
                    sql.executeQuery(
                            "SELECT name,tbl_name FROM sqlite_master WHERE type='index' AND name LIKE 'lineage_idx_%'")) {
                var names = new java.util.HashSet<String>();
                while (rows.next()) {
                    names.add(rows.getString(1));
                    assertTrue(rows.getString(2).startsWith("lineage_"));
                }
                assertEquals(
                        java.util.Set.of(
                                "lineage_idx_shared_records_active",
                                "lineage_idx_entities_parent_id",
                                "lineage_idx_documents_original_key",
                                "lineage_idx_documents_normalized_key",
                                "lineage_idx_derivations_target",
                                "lineage_idx_relations_document_id",
                                "lineage_idx_relations_source",
                                "lineage_idx_relations_target",
                                "lineage_idx_upload_contents_owner"),
                        names);
            }
        }
        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        data, "sqlite", "shared", new ObjectMapper(), false, "lineage_", true)
                .close();
        assertTrue(data.closed);
        for (String prefix : new String[] {"bad-prefix", "x;DROP", "a".repeat(21)}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                    data,
                                    "sqlite",
                                    "shared",
                                    new ObjectMapper(),
                                    false,
                                    prefix,
                                    false));
        }
    }
}
