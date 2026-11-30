package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class ImportHistoryWriterTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final LineageSharedRecordLimitsDO LIMITS = new LineageSharedRecordLimitsDO(1000, 0, 0);
    private JdbcTemplate jdbc;
    private LineageRepository repository;

    @Before
    public void setUp() throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        repository = LineageLocalStorage.open(source, "sqlite", "", new ObjectMapper());
        jdbc = new JdbcTemplate(source);
    }

    private Map<String, Object> start() {
        return Map.of("operation", "import", "dry_run", false, "started_at", 2, "total", 2);
    }

    private Map<String, Object> file(String name) {
        return Map.of("filename", name, "sha256", "digest", "byte_size", 10, "storage_key", "staged", "application", "FSIS");
    }

    @Test
    public void testMissingOriginalRollsBackInputAndRetryArchivesOnce() {
        var job = repository.createSharedRecord("jobs", "batch", start(), true, 0, LIMITS);
        var inputs = Map.<String, Object>of("files", List.of(file("a"), file("b")));
        var missing = assertThrows(LineageDataValidationException.class,
                () -> repository.createSharedRecord("job-inputs", "batch", inputs, false, 0, LIMITS));
        assertEquals(List.of("a", "b"), missing.getIssues().stream().map(LineageIssue::document).toList());
        assertNull(repository.sharedRecord("job-inputs", "batch"));
        assertEquals(0, jdbc.queryForList("SELECT item FROM import_file").size());
        jdbc.update("INSERT INTO upload_contents(storage_key,owner_kind,owner_id,content) VALUES('staged','jobs','batch',?)", new byte[]{1});
        repository.createSharedRecord("job-inputs", "batch", inputs, false, 0, LIMITS);
        assertEquals(1, jdbc.queryForList("SELECT digest FROM import_original").size());
        var terminal = Map.<String, Object>of("operation", "import", "status", "failed", "failed_files", List.of("b"));
        repository.updateSharedRecord(job, terminal, false, 0, 1000);
        assertEquals(List.of("uncommitted", "failed"), jdbc.queryForList("SELECT outcome FROM import_file ORDER BY item", String.class));
    }

    @Test
    public void testFailedFinalizationRollsBackVersionAndBatchStatus() {
        var job = repository.createSharedRecord("jobs", "batch", start(), true, 0, LIMITS);
        jdbc.execute("ALTER TABLE import_file RENAME TO unavailable");
        var terminal = Map.<String, Object>of("operation", "import", "status", "succeeded");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> repository.updateSharedRecord(job, terminal, false, 0, 1000));
        assertEquals(job.version(), repository.sharedRecord("jobs", "batch").version());
        assertEquals("processing", jdbc.queryForObject("SELECT status FROM import_batch", String.class));
        jdbc.execute("ALTER TABLE unavailable RENAME TO import_file");
        repository.updateSharedRecord(job, terminal, false, 0, 1000);
        assertEquals("succeeded", jdbc.queryForObject("SELECT status FROM import_batch", String.class));
    }

    @Test
    public void testFailedReassignmentDiscardsSelection() {
        var job = repository.createSharedRecord("jobs", "move", Map.of("operation", "reassign"), true, 0, LIMITS);
        repository.createSharedRecord("job-inputs", "move", Map.of("documents", List.of(Map.of("dataset_id", "absent")), "schema", "S"), false, 0, LIMITS);
        jdbc.update("INSERT INTO import_move(job,source) VALUES ('move','id')");
        repository.updateSharedRecord(job, Map.of("operation", "reassign", "status", "failed"), false, 0, 1000);
        assertTrue(jdbc.queryForList("SELECT job FROM import_move").isEmpty());
    }
}
