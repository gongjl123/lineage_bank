package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;

import com.icbc.val.infrastructure.lineage.local.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;

import static org.junit.Assert.*;

public class LineageQueryRecordWriterIntegrationTest extends QueryProjectionFixture {
    @Test
    public void testReorderChangesOnlyOrdinalAndKeepsExactPagination() throws Exception {
        mapped = orderedProjection("first", "second");
        publish();
        var before = recordDetails();
        execute(
                "CREATE TRIGGER keep_payload_delete BEFORE DELETE ON query_records WHEN OLD.kind IN ('EVIDENCE','DEFINITION') BEGIN SELECT RAISE(ABORT,'stable payload deleted'); END");
        execute(
                "CREATE TRIGGER keep_payload_insert BEFORE INSERT ON query_records WHEN NEW.kind IN ('EVIDENCE','DEFINITION') BEGIN SELECT RAISE(ABORT,'stable payload inserted'); END");
        execute(
                "CREATE TRIGGER keep_payload_update BEFORE UPDATE ON query_records BEGIN SELECT RAISE(ABORT,'stable payload updated'); END");
        mapped = orderedProjection("second", "first");
        publish();
        same(before, recordDetails());
        assertStoredOrder();
        List<String> expected;
        try (var rows = mapped.streamQueryRecords()) {
            expected =
                    rows.filter(
                                    row ->
                                            "mapped".equals(row.view())
                                                    && row.kind()
                                                            == LineageRecordQueryDO.Kind.DEFINITION)
                            .sorted(Comparator.comparingLong(LineageQueryRecordDO::ordinal))
                            .map(LineageQueryRecordDO::id)
                            .toList();
        }
        var actual = new ArrayList<String>();
        for (int offset = 0; offset < expected.size(); offset++) {
            var query =
                    new LineageRecordQueryDO(
                            LineageRecordQueryDO.Kind.DEFINITION,
                            "mapped",
                            "column:S.OUT::ID",
                            "",
                            "",
                            "",
                            "",
                            "",
                            offset,
                            1);
            actual.addAll(
                    reader(10000, 16 * 1024 * 1024)
                            .read(null, s -> s.records(query))
                            .items()
                            .stream()
                            .map(LineageProjectionRecordDO::id)
                            .toList());
        }
        assertEquals(expected, actual);
        assertEquals(
                0,
                count(
                        "SELECT count(*) FROM query_records l LEFT JOIN query_records e ON e.id=l.target WHERE l.kind='BUSINESS_LINK' AND e.id IS NULL"));
    }

    @Test
    public void testFailedOrdinalUpdateRollsBackEverything() throws Exception {
        mapped = orderedProjection("first", "second");
        publish();
        var before = recordDetails();
        var revision = repository.revision();
        var order = storedOrder();
        execute(
                "CREATE TRIGGER fail_ordinal BEFORE UPDATE OF ordinal ON query_record_order BEGIN SELECT RAISE(ABORT,'ordinal update failed'); END");
        mapped = orderedProjection("second", "first");
        assertThrows(RuntimeException.class, this::publish);
        assertEquals(revision, repository.revision());
        same(before, recordDetails());
        same(order, storedOrder());
        execute("DROP TRIGGER fail_ordinal");
        publish();
        assertStoredOrder();
    }

    @Test
    public void testOldPositionalIdsConvertAtomicallyAndCanBeRead() throws Exception {
        publish();
        // Existing opaque IDs can be converted in the same publication transaction.
        execute(
                "UPDATE query_records SET target=(SELECT e.view_name||':EVIDENCE:'||e.ordinal FROM query_records e WHERE e.id=query_records.target) WHERE kind='BUSINESS_LINK'");
        execute("UPDATE query_records SET id=view_name||':'||kind||':'||ordinal");
        var legacy = recordDetails();
        var revision = repository.revision();
        execute(
                "CREATE TRIGGER fail_identity_conversion BEFORE INSERT ON query_records WHEN NEW.kind='DEFINITION' BEGIN SELECT RAISE(ABORT,'identity conversion failed'); END");
        assertThrows(RuntimeException.class, this::publish);
        same(legacy, recordDetails());
        assertEquals(revision, repository.revision());
        execute("DROP TRIGGER fail_identity_conversion");
        publish();
        assertStoredOrder();
        assertEquals(
                0,
                count(
                        "SELECT count(*) FROM query_records l LEFT JOIN query_records e ON e.id=l.target WHERE l.kind='BUSINESS_LINK' AND e.id IS NULL"));
        reader(10000, 16 * 1024 * 1024)
                .read(
                        null,
                        s ->
                                s.records(
                                        new LineageRecordQueryDO(
                                                LineageRecordQueryDO.Kind.EVIDENCE,
                                                "mapped",
                                                "column:S.C::ID",
                                                "",
                                                "",
                                                "",
                                                "",
                                                "",
                                                0,
                                                10)));
    }

    @Test
    public void testMetadataChangeKeepsIdentitiesAndPublishesChangedNames() throws Exception {
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "metadata",
                        "metadata.sql",
                        List.of(
                                d(
                                        ScopedReference.encode("APP", "S.OUT::ID"),
                                        LineageSource.column(
                                                ScopedReference.encode("APP", "S.IN::ID"), "p"))),
                        Map.of("application", "APP"));
        var graph = new LineageGraph(List.of(document), List.of(), relation -> true);
        var tables = List.of(new DqcTable("1", "APP", "S", "OUT", "账户表", "1", "Y"));
        mapped =
                new MappedLineageGraph(
                        graph,
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        new DqcMetadataCatalog(
                                true, tables, List.of(new DqcColumn("1", "1", "ID", "账户编号", "1"))));
        publish();
        var before = recordDetails();
        mapped =
                mapped.withMetadata(
                        NameDictionary.empty(),
                        new DqcMetadataCatalog(
                                true,
                                tables,
                                List.of(new DqcColumn("1", "1", "ID", "新版账户编号", "2"))));
        publish();
        var after = recordDetails();
        assertEquals(before.keySet(), after.keySet());
        assertNotEquals(before, after);
        assertTrue(json.writeValueAsString(after).contains("新版账户"));
        assertStoredOrder();
    }

    private MappedLineageGraph orderedProjection(String... ids) {
        var documents =
                Arrays.stream(ids)
                        .map(
                                id ->
                                        new LineageDocumentDO(
                                                "1.0",
                                                id,
                                                id + ".sql",
                                                List.of(
                                                        d(
                                                                "S.OUT::ID",
                                                                LineageSource.column(
                                                                        "S.IN::ID", "p")),
                                                        d(
                                                                "S.OUT::ID",
                                                                LineageSource.column(
                                                                        "S.IN::ID", "p"))),
                                                Map.<String, Object>of()))
                        .toList();
        return new MappedLineageGraph(
                new LineageGraph(documents, List.of(), relation -> true),
                TableNameMapper.empty(),
                NameDictionary.empty());
    }

    private Map<String, Long> storedOrder() throws Exception {
        var result = new TreeMap<String, Long>();
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery(
                                "SELECT r.id,o.ordinal FROM query_records r JOIN query_record_order o ON o.id=r.id")) {
            while (rows.next()) {
                result.put(rows.getString(1), rows.getLong(2));
            }
        }
        return result;
    }

    private void assertStoredOrder() throws Exception {
        var expected = new TreeMap<String, Long>();
        try (var rows = mapped.streamQueryRecords()) {
            rows.forEach(
                    row ->
                            assertNull(
                                    "duplicate query identity",
                                    expected.put(row.id(), row.ordinal())));
        }
        same(expected, storedOrder());
    }

    @Test
    public void testSharedContentPreservesPagesBudgetsAndRemovesUnreferencedContent()
            throws Exception {
        execute("INSERT INTO query_contents(id,detail) VALUES ('orphan','{}')");
        largeProjection();
        publish();
        assertEquals(0, count("SELECT count(*) FROM query_contents WHERE id='orphan'"));
        assertTrue(count("SELECT count(*) FROM query_contents") > 0);
        assertTrue(
                count("SELECT count(*) FROM query_records WHERE content_id IS NOT NULL")
                        > count("SELECT count(*) FROM query_contents"));
        Map<String, Object> expected = new TreeMap<>();
        try (var rows = mapped.streamQueryRecords()) {
            rows.forEach(row -> expected.put(row.id(), json.valueToTree(row.detail())));
        }
        same(expected, recordDetails());
        var query =
                new LineageRecordQueryDO(
                        LineageRecordQueryDO.Kind.DEFINITION,
                        "mapped",
                        "column:S.C::ID",
                        "",
                        "",
                        "",
                        "",
                        "",
                        0,
                        10);
        var page = reader(10000, 16 * 1024 * 1024).read(null, s -> s.records(query));
        assertEquals(1, page.items().size());
        assertTrue(page.items().get(0).detail().containsKey("transform_logic"));
        assertThrows(
                LineageReadLimitException.class,
                () -> reader(10000, 10000).read(null, s -> s.records(query)));
        execute(
                "CREATE TRIGGER unchanged_content BEFORE INSERT ON query_contents BEGIN SELECT RAISE(ABORT,'shared content rewritten'); END");
        publish();
        same(expected, recordDetails());
        execute("DROP TRIGGER unchanged_content");
        mapped =
                new MappedLineageGraph(
                        new LineageGraph(List.of(), List.of(), relation -> true),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        publish();
        assertEquals(0, count("SELECT count(*) FROM query_contents"));
    }

    @Test
    public void testSharedContentFailedWriteRollsBackRecordsAndContentsTogether() throws Exception {
        publish();
        var before = recordDetails();
        var revision = repository.revision();
        largeProjection();
        execute(
                "CREATE TRIGGER fail_after_shared BEFORE INSERT ON query_records WHEN NEW.kind='DEFINITION'"
                        + " BEGIN SELECT RAISE(ABORT,'failure after shared contents inserted'); END");
        assertThrows(RuntimeException.class, this::publish);
        same(before, recordDetails());
        assertEquals(revision, repository.revision());
        assertEquals(0, count("SELECT count(*) FROM query_contents"));
    }

    @Test
    public void testInitialWriteRestoresOldContentsAfterFailure() throws Exception {
        execute("INSERT INTO query_contents(id,detail) VALUES ('old','{}')");
        var before = recordDetails();
        var order = storedOrder();
        var revision = repository.revision();
        largeProjection();
        execute("CREATE TRIGGER fail_record BEFORE INSERT ON query_records WHEN NEW.kind='DEFINITION'"
                + " BEGIN SELECT RAISE(ABORT,'failed after content write'); END");
        assertThrows(RuntimeException.class, this::publish);
        same(before, recordDetails());
        same(order, storedOrder());
        assertEquals(revision, repository.revision());
        assertEquals(1, count("SELECT count(*) FROM query_contents"));
        assertEquals(1, count("SELECT count(*) FROM query_contents WHERE id='old'"));
    }

    private void largeProjection() {
        String sql = "SELECT A.ID AS ID FROM S.A A /*" + "共享条件".repeat(10000) + "*/";
        var logic =
                Map.<String, Map<String, Object>>of(
                        "p", Map.of("sql_fragment", sql, "expression", "A.ID"));
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "large",
                        "large.sql",
                        List.of(
                                new Derivation(
                                        "S.C::ID",
                                        List.of(LineageSource.column("S.A::ID", "p")),
                                        logic,
                                        Map.of()),
                                new Derivation(
                                        "S.B::ID",
                                        List.of(LineageSource.column("S.A::ID", "p")),
                                        logic,
                                        Map.of())),
                        Map.of());
        mapped =
                new MappedLineageGraph(
                        new LineageGraph(List.of(document), List.of(), relation -> true),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
    }

    private long count(String sql) throws Exception {
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows = s.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    @Test
    public void testUnchangedQueryRecordsAreNotRewritten() throws Exception {
        publish();
        for (String operation : List.of("INSERT", "UPDATE", "DELETE")) {
            execute(
                    "CREATE TRIGGER unchanged_"
                            + operation
                            + " BEFORE "
                            + operation
                            + " ON query_records BEGIN SELECT RAISE(ABORT,'unchanged query record rewritten'); END");
            execute(
                    "CREATE TRIGGER unchanged_order_"
                            + operation
                            + " BEFORE "
                            + operation
                            + " ON query_record_order BEGIN SELECT RAISE(ABORT,'unchanged order rewritten'); END");
        }
        publish();
        reader(10000, 16 * 1024 * 1024).read(null, s -> s.mapped().nodes(List.of("table:S.B")));
    }

    @Test
    public void testFirstImportWithEmptyPublicationSkipsComparison() throws Exception {
        var populated = mapped;
        mapped =
                new MappedLineageGraph(
                        new LineageGraph(List.of(), List.of(), relation -> true),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        publish();
        assertEquals(5, recordDetails().size());
        mapped = populated;
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            var checked =
                    (java.sql.Connection)
                            java.lang.reflect.Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {java.sql.Connection.class},
                                    (proxy, method, args) -> {
                                        if ("prepareStatement".equals(method.getName())
                                                && args[0] instanceof String sql
                                                && sql.matches(
                                                        "(?is).*\\bWHERE\\s+id\\s+IN\\s*\\(.*")) {
                                            throw new AssertionError(
                                                    "First import must not look up each batch of new IDs");
                                        }
                                        try {
                                            return method.invoke(connection, args);
                                        } catch (
                                                java.lang.reflect.InvocationTargetException
                                                        failure) {
                                            throw failure.getCause();
                                        }
                                    });
            var factory =
                    com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(source)
                            .getSqlSessionFactory();
            factory.getConfiguration()
                    .setEnvironment(
                            new org.apache.ibatis.mapping.Environment(
                                    "writer-test",
                                    new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(),
                                    source));
            try (var session = factory.openSession(checked)) {
                var mapper =
                        session.getMapper(
                                com.icbc.val.infrastructure.mapper.LineageImportMapper.class);
                new LineageQueryRecordWriter(
                                checked,
                                mapper,
                                json,
                                "query_records",
                                "query_contents",
                                "query_record_order",
                                false)
                        .write(mapped, () -> {});
                session.commit();
            }
        }
        Map<String, Object> expected = new TreeMap<>();
        try (var rows = mapped.streamQueryRecords()) {
            rows.forEach(row -> expected.put(row.id(), json.valueToTree(row.detail())));
        }
        same(expected, recordDetails());
    }

    @Test
    public void testFailedFirstImportRestoresEmptyMetadataAndPublication() throws Exception {
        var populated = mapped;
        mapped =
                new MappedLineageGraph(
                        new LineageGraph(List.of(), List.of(), relation -> true),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        publish();
        var before = repository.revision();
        var metadata = recordDetails();
        assertEquals(5, metadata.size());
        execute(
                "CREATE TRIGGER fail_first_import BEFORE INSERT ON query_records WHEN NEW.kind='DEFINITION'"
                        + " BEGIN SELECT RAISE(ABORT,'test first import failure'); END");
        mapped = populated;
        assertThrows(RuntimeException.class, this::publish);
        assertEquals(before, repository.revision());
        same(metadata, recordDetails());
        execute("DROP TRIGGER fail_first_import");
        publish();
        assertTrue(recordDetails().size() > 5);
    }

    @Test
    public void testEvenOneExistingDetailKeepsIncrementalComparison() throws Exception {
        publish();
        String retained;
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery(
                                "SELECT id FROM query_records WHERE kind='DEFINITION' LIMIT 1")) {
            assertTrue(rows.next());
            retained = rows.getString(1);
        }
        execute("DELETE FROM query_records WHERE id<>'" + retained + "'");
        execute(
                "CREATE TRIGGER keep_existing_detail BEFORE INSERT ON query_records WHEN NEW.id='"
                        + retained
                        + "' BEGIN SELECT RAISE(ABORT,'unchanged detail must not be replaced'); END");
        publish();
        assertTrue(recordDetails().size() > 5);
    }

    @Test
    public void testChangedQueryRecordsAndRemovedRowsMatchTheNewProjection() throws Exception {
        publish();
        // Reuse the same identities with different content and remove records from the old graph.
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "mapped",
                        "mapped.sql",
                        List.of(d("S.OUT::ID", LineageSource.column("S.NEW::ID", "changed"))),
                        Map.of("business_line", "east"));
        var nextRaw = new LineageGraph(List.of(document), List.of(), relation -> true);
        var next = new MappedLineageGraph(nextRaw, TableNameMapper.empty(), NameDictionary.empty());
        var changed =
                new LineageStoredDocumentDO(
                        "mapped",
                        "east",
                        "mapped.json",
                        "new-hash",
                        json.readTree("{}"),
                        document,
                        List.of(),
                        Instant.now());
        var before = repository.revision();
        var lease = repository.acquireWrite("changed-projection", 120000);
        try {
            repository.applyChanges(
                    List.of(changed), List.of(), nextRaw, ignored -> {}, lease, before, next);
        } finally {
            repository.releaseWrite(lease);
        }
        Map<String, Object> actual = new TreeMap<>();
        try (var connection = source.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT id,detail FROM query_records")) {
            while (rows.next()) {
                actual.put(rows.getString(1), json.readTree(rows.getString(2)));
            }
        }
        Map<String, Object> expected = new TreeMap<>();
        try (var rows = next.streamQueryRecords()) {
            rows.forEach(row -> expected.put(row.id(), json.valueToTree(row.detail())));
        }
        same(expected, actual);
        assertEquals("new-hash", repository.loadDocuments().get(0).hash());
        assertNotEquals(before, repository.revision());
    }

    @Test
    public void testFailedRecordReplacementRollsBackThePublication() throws Exception {
        publish();
        var before = repository.revision();
        var oldDetail = new AtomicReference<String>();
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery("SELECT detail FROM query_records WHERE id='raw:STATS:0'")) {
            assertTrue(rows.next());
            oldDetail.set(rows.getString(1));
        }
        execute(
                "CREATE TRIGGER fail_record_replace BEFORE INSERT ON query_records WHEN NEW.id='raw:STATS:0' BEGIN SELECT RAISE(ABORT,'test record replacement failure'); END");
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "mapped",
                        "mapped.sql",
                        List.of(d("S.NEXT::ID", LineageSource.column("S.NEW::ID", "changed"))),
                        Map.of("business_line", "east"));
        var nextRaw = new LineageGraph(List.of(document), List.of(), relation -> true);
        var next = new MappedLineageGraph(nextRaw, TableNameMapper.empty(), NameDictionary.empty());
        var changed =
                new LineageStoredDocumentDO(
                        "mapped",
                        "east",
                        "mapped.json",
                        "failed-hash",
                        json.readTree("{}"),
                        document,
                        List.of(),
                        Instant.now());
        var lease = repository.acquireWrite("record-update-failure", 120000);
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            repository.applyChanges(
                                    List.of(changed),
                                    List.of(),
                                    nextRaw,
                                    ignored -> {},
                                    lease,
                                    before,
                                    next));
        } finally {
            repository.releaseWrite(lease);
        }
        assertEquals(before, repository.revision());
        assertEquals("hash", repository.loadDocuments().get(0).hash());
        assertNull(repository.committedRevision("record-update-failure"));
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery("SELECT detail FROM query_records WHERE id='raw:STATS:0'")) {
            assertTrue(rows.next());
            assertEquals(oldDetail.get(), rows.getString(1));
        }
        execute("DROP TRIGGER fail_record_replace");
        publish();
    }

    @Test
    public void testRecordComparisonSpansMultipleBatches() throws Exception {
        var definitions = new ArrayList<Derivation>();
        for (int i = 0; i < 520; i++) {
            definitions.add(d("S.OUT::F" + i, LineageSource.column("S.IN::F" + i, "p")));
        }
        var document =
                new LineageDocumentDO(
                        "1.0", "many", "many.sql", definitions, Map.of("business_line", "east"));
        var graph = new LineageGraph(List.of(document), List.of(), relation -> true);
        mapped = new MappedLineageGraph(graph, TableNameMapper.empty(), NameDictionary.empty());
        publish();
        var changedDefinitions = new ArrayList<Derivation>();
        for (int i = 0; i < 520; i++) {
            changedDefinitions.add(
                    d("S.OUT::F" + i, LineageSource.column("S.IN::F" + i, "changed")));
        }
        var changedDocument =
                new LineageDocumentDO(
                        "1.0",
                        "many",
                        "many.sql",
                        changedDefinitions,
                        Map.of("business_line", "east"));
        var changedGraph = new LineageGraph(List.of(changedDocument), List.of(), relation -> true);
        mapped =
                new MappedLineageGraph(
                        changedGraph, TableNameMapper.empty(), NameDictionary.empty());
        publish();
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery(
                                "SELECT detail FROM query_records WHERE kind='DEFINITION'")) {
            while (rows.next()) {
                assertEquals(
                        "changed",
                        json.readTree(rows.getString(1))
                                .path("sources")
                                .get(0)
                                .path("path")
                                .asText());
            }
        }
        for (String operation : List.of("INSERT", "UPDATE", "DELETE")) {
            execute(
                    "CREATE TRIGGER multi_"
                            + operation
                            + " BEFORE "
                            + operation
                            + " ON query_records BEGIN SELECT RAISE(ABORT,'unchanged batch rewritten'); END");
        }
        publish();
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery(
                                "SELECT count(*) FROM query_records WHERE kind='DEFINITION'")) {
            assertTrue(rows.next());
            assertEquals(1040, rows.getInt(1));
        }
    }
}
