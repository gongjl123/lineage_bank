package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.Assert.*;

public class IncrementalProjectionWriterIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    public void testApplicationMovePublishesOwnedDetailsAndRetainsSharedSource() throws Exception {
        var source = source();
        try (var repository = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", "")) {
            var initial = document("old", "S.A::ID", "S.SHARED::ID", "hash");
            var kept = document("kept", "S.B::ID", "S.SHARED::ID", "other");
            var moved = document("new", "Q.A::ID", "S.SHARED::ID", "hash");
            repository.replaceAll(List.of(initial, kept), graph(List.of(initial, kept)));
            var unchanged = rows(source, "SELECT * FROM relations WHERE document_id='kept'");
            var result = List.of(moved, kept);
            var lease = repository.acquireWrite("relocate", 120000);
            try {
                repository.applyChanges(new LineageDocumentChangesDO(List.of(moved), List.of(initial.id()), true),
                        graph(result), ignored -> {}, lease, repository.revision(), null, () -> {});
            } finally {
                repository.releaseWrite(lease);
            }
            assertFalse(unchanged.isEmpty());
            assertEquals(unchanged, rows(source, "SELECT * FROM relations WHERE document_id='kept'"));
            assertEquivalent(source, result);
        }
    }

    @Test
    public void testUpdatesOnlyChangedRowsAndSharedEffectsAndMatchesFullProjection()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "")) {
            var a = document("a", "S.A::ID", "S.RAW::ID", "v1");
            var b = document("b", "S.B::ID", "S.A::ID", "v1");
            var c = document("c", "S.C::ID", "S.OTHER::ID", "v1");
            List<LineageStoredDocumentDO> initial = List.of(a, b, c);
            // Upgrade from existing storage: even legacy global-index issue IDs must stay intact.
            repository.replaceAll(initial, graph(initial), ignored -> {});
            // Formatting/key-order differences from a previous JVM are not data changes.
            try (Connection connection = source.getConnection();
                    var update =
                            connection.prepareStatement(
                                    "UPDATE relations SET detail=? WHERE document_id='c'")) {
                String detail =
                        rows(source, "SELECT detail FROM relations WHERE document_id='c'")
                                .get(0)
                                .get(0);
                update.setString(
                        1,
                        json.writerWithDefaultPrettyPrinter()
                                .writeValueAsString(json.readTree(detail)));
                update.executeUpdate();
            }
            List<List<String>> cRows =
                    rows(source, "SELECT * FROM relations WHERE document_id='c'");
            List<List<String>> cPayloads =
                    rows(source, "SELECT key,hex(data) FROM payloads WHERE key LIKE '%:c:%'");
            try (Connection connection = source.getConnection();
                    var sql = connection.createStatement()) {
                for (String action : List.of("INSERT", "UPDATE", "DELETE")) {
                    String prefix = "DELETE".equals(action) ? "OLD" : "NEW";
                    sql.execute(
                            "CREATE TRIGGER protect_c_"
                                    + action
                                    + " BEFORE "
                                    + action
                                    + " ON documents WHEN "
                                    + prefix
                                    + ".id='c' BEGIN SELECT RAISE(ABORT,'unaffected document was rewritten'); END");
                    sql.execute(
                            "CREATE TRIGGER protect_c_relation_"
                                    + action
                                    + " BEFORE "
                                    + action
                                    + " ON relations WHEN "
                                    + prefix
                                    + ".document_id='c' BEGIN SELECT RAISE(ABORT,'unaffected relation was rewritten'); END");
                }
            }
            var changed = document("b", "S.B::ID", "S.NEW::ID", "v2");
            var d = document("d", "S.NEW::ID", "S.B::ID", "v1");
            List<LineageStoredDocumentDO> next = List.of(a, changed, c, d);
            List<ImportProgress> progress = new ArrayList<>();
            publish(repository, List.of(changed, d), List.of(), next, progress::add);
            assertEquals(cRows, rows(source, "SELECT * FROM relations WHERE document_id='c'"));
            assertEquals(
                    cPayloads,
                    rows(source, "SELECT key,hex(data) FROM payloads WHERE key LIKE '%:c:%'"));
            assertEquivalent(source, next);
            long previous = 0;
long total = 0;

            for (ImportProgress item : progress) {
                if ("writing".equals(item.phase()) && item.total() > 0) {
                    assertTrue(item.completed() >= previous);
                    assertTrue(item.completed() <= item.total());
                    if (total > 0) {
                        assertEquals(total, item.total());
                    }
                    previous = item.completed();
                    total = item.total();
                }
            }
            assertTrue(total > 0);
            assertEquals(total, previous);
            assertEquals("committing", progress.get(progress.size() - 1).phase());
            // Deleting a target document must retain references to its now-external nodes.
            next = List.of(changed, c);
            publish(repository, List.of(), List.of("a", "d"), next, ignored -> {});
            assertEquivalent(source, next);
            assertEquals(4, rows(source, "SELECT key FROM payloads").size());
            assertFalse(
                    json.readTree(
                                    rows(
                                                    source,
                                                    "SELECT detail FROM entities WHERE id='column:S.NEW::ID'")
                                            .get(0)
                                            .get(0))
                            .path("defined")
                            .asBoolean(true));
            // A metadata-only document change reuses payload keys but updates their contents.
            var renamed =
                    new LineageStoredDocumentDO(
                            changed.id(),
                            changed.line(),
                            "renamed.json",
                            changed.hash(),
                            json.readTree("{\"changed\":true}"),
                            changed.normalized(),
                            List.of(),
                            Instant.now());
            publish(repository, List.of(renamed), List.of(), List.of(renamed, c), ignored -> {});
            assertEquals(
                    "renamed.json",
                    repository.loadDocuments().stream()
                            .filter(v -> "b".equals(v.id()))
                            .findFirst()
                            .orElseThrow()
                            .filename());
            assertEquivalent(source, List.of(renamed, c));
            // No projection changes must issue no row writes or invented progress.
            progress.clear();
            publish(repository, List.of(), List.of(), List.of(renamed, c), progress::add);
            assertTrue(
                    progress.stream()
                            .filter(v -> "writing".equals(v.phase()))
                            .allMatch(v -> v.total() == 0));
        }
    }

    @Test
    public void testRollsBackExecutedBatchesAndRevisionAndNeverPublishesPartialProgressAsSuccess()
            throws Exception {
        SQLiteDataSource source = source();
        try (LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "")) {
            var original = document("original", "S.OLD::ID", "S.IN::ID", "v1");
            publish(repository, List.of(original), List.of(), List.of(original), ignored -> {});
            DatabaseRevision before = repository.revision();
            List<LineageStoredDocumentDO> next = new ArrayList<>();
            for (int i = 0; i < 601; i++) {
                next.add(
                        document(
                                String.format("doc-%04d", i),
                                "S.T" + i + "::ID",
                                "S.IN::ID",
                                "v1"));
            }
            try (Connection connection = source.getConnection();
                    var sql = connection.createStatement()) {
                sql.execute(
                        "CREATE TRIGGER fail_late BEFORE INSERT ON relations WHEN NEW.document_id='doc-0550' "
                                + "BEGIN SELECT RAISE(ABORT,'late relation failure'); END");
            }
            List<ImportProgress> progress = new ArrayList<>();
            assertThrows(
                    LineageStorageException.class,
                    () -> publish(repository, next, List.of("original"), next, progress::add));
            assertTrue(progress.stream().anyMatch(p -> p.completed() >= 500));
            assertFalse(progress.stream().anyMatch(p -> "committing".equals(p.phase())));
            assertEquals(before, repository.revision());
            assertEquals(1, rows(source, "SELECT operation_id FROM operation_publications").size());
            assertEquivalent(source, List.of(original));
            try (Connection connection = source.getConnection();
                    var sql = connection.createStatement()) {
                sql.execute("DROP TRIGGER fail_late");
            }
            assertThrows(
                    AssertionError.class,
                    () ->
                            publish(
                                    repository,
                                    next,
                                    List.of("original"),
                                    next,
                                    p -> {
                                        if ("committing".equals(p.phase())) {
                                            throw new AssertionError("before atomic commit");
                                        }
                                    }));
            assertEquals(before, repository.revision());
            assertEquivalent(source, List.of(original));
            publish(repository, next, List.of("original"), next, ignored -> {});
            assertEquivalent(source, next);
            assertEquals(601, repository.loadDocuments().size());
            publish(
                    repository,
                    List.of(),
                    next.stream().map(LineageStoredDocumentDO::id).toList(),
                    List.of(),
                    ignored -> {});
            assertEquivalent(source, List.of());
            assertEquals(0, rows(source, "SELECT key FROM payloads").size());
        }
    }

    private void publish(
            LineageRepositoryImpl repository,
            List<LineageStoredDocumentDO> changed,
            List<String> removed,
            List<LineageStoredDocumentDO> all,
            Consumer<ImportProgress> progress) {
        String operation = UUID.randomUUID().toString();
        WriteLease lease = repository.acquireWrite(operation, 120000);
        try {
            repository.applyChanges(
                    changed, removed, graph(all), progress, lease, repository.revision());
        } finally {
            repository.releaseWrite(lease);
        }
    }

    private LineageStoredDocumentDO document(String id, String target, String source, String hash)
            throws Exception {
        LineageDocumentDO normalized =
                new LineageDocumentDO(
                        "1.0",
                        id,
                        id + ".sql",
                        List.of(
                                new Derivation(
                                        target,
                                        List.of(LineageSource.column(source, "p")),
                                        Map.of("p", Map.of("expression", source, "ywgsbm", "test")),
                                        Map.of())),
                        Map.of());
        return new LineageStoredDocumentDO(
                id,
                "east",
                id + ".json",
                hash,
                json.readTree("{}"),
                normalized,
                List.of(),
                Instant.EPOCH);
    }

    private LineageGraph graph(List<LineageStoredDocumentDO> documents) {
        return new LineageGraph(
                documents.stream().map(LineageStoredDocumentDO::normalized).toList(),
                documents.stream().flatMap(d -> d.issues().stream()).toList());
    }

    private ImportBatch batch() {
        return new ImportBatch(UUID.randomUUID().toString(), 1, 0, 1, 0, Instant.now());
    }

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource result = new SQLiteDataSource();
        result.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return result;
    }

    private List<List<String>> rows(SQLiteDataSource source, String query) throws Exception {
        List<List<String>> result = new ArrayList<>();
        try (Connection connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery(query)) {
            while (rows.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
                    String value = rows.getString(i);
                    if (List.of("detail", "data").contains(rows.getMetaData().getColumnName(i))) {
                        value =
                                json.writer()
                                        .with(
                                                com.fasterxml.jackson.databind.SerializationFeature
                                                        .ORDER_MAP_ENTRIES_BY_KEYS)
                                        .writeValueAsString(json.readValue(value, Object.class));
                    }
                    row.add(value);
                }
                result.add(row);
            }
        }
        result.sort(Comparator.comparing(Object::toString));
        return result;
    }

    private void assertEquivalent(SQLiteDataSource source, List<LineageStoredDocumentDO> documents)
            throws Exception {
        SQLiteDataSource fresh = source();
        try (LineageRepositoryImpl reference =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        fresh, "sqlite", "")) {
            reference.replaceAll(documents, graph(documents));
            for (String name : List.of("documents", "entities", "derivations", "relations")) {
                assertEquals(
                        name,
                        rows(fresh, "SELECT * FROM " + name),
                        rows(source, "SELECT * FROM " + name));
            }
            assertEquals(
                    rows(
                            fresh,
                            "SELECT code,severity,document_id,location,message,data FROM issues"),
                    rows(
                            source,
                            "SELECT code,severity,document_id,location,message,data FROM issues"));
            assertTrue(rows(source, "PRAGMA foreign_key_check").isEmpty());
        }
    }
}
