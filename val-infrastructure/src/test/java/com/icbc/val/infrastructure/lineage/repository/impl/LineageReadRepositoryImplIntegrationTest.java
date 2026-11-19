package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.icbc.val.common.exception.LineageStorageException;

import com.icbc.val.domain.model.lineage.DatabaseRevision;

import com.icbc.val.domain.model.lineage.Derivation;

import com.icbc.val.domain.model.lineage.LineageDocumentDO;

import com.icbc.val.domain.model.lineage.LineageSource;

import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;

import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;

import com.icbc.val.domain.model.lineage.exception.LineageReadVersionException;

import com.icbc.val.domain.model.lineage.graph.LineageGraph;

import com.icbc.val.domain.model.lineage.query.*;

import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;

import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;

import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;

import java.lang.reflect.InvocationTargetException;

import java.lang.reflect.Proxy;

import java.sql.Connection;

import java.sql.SQLException;

import java.time.Instant;

import java.util.ArrayList;

import java.util.List;

import java.util.Map;

import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.Rule;

import org.junit.Test;

import org.junit.rules.TemporaryFolder;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import org.sqlite.SQLiteDataSource;

import static org.junit.Assert.*;

public class LineageReadRepositoryImplIntegrationTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testNameScopesMatchCatalogQualifiedIdsAndKeepApplicationIsolation()
            throws Exception {

        String reference =
                com.icbc.val.domain.model.lineage.graph.ScopedReference.encode("APP", "DB.S.T::ID");

        String other =
                com.icbc.val.domain.model.lineage.graph.ScopedReference.encode(
                        "OTHER", "DB.S.T::ID");

        var fixture =
                fixture(
                        List.of(
                                document("catalog", reference, List.of()),
                                document("other", other, List.of())),
                        row -> true);

        reader(fixture.source(), 1000, 1024 * 1024)
                .read(
                        null,
                        session -> {
                            var tableName =
                                    new LineageNodeSearchDO(
                                            "中文表",
                                            "all",
                                            "",
                                            "",
                                            "all",
                                            "",
                                            "",
                                            "",
                                            "",
                                            "",
                                            List.of(new LineageNameMatchDO("APP", "S", "T", "")),
                                            0,
                                            20);

                            assertEquals(2, session.search(tableName).total());

                            var fieldName =
                                    new LineageNodeSearchDO(
                                            "中文字段",
                                            "all",
                                            "",
                                            "",
                                            "all",
                                            "",
                                            "",
                                            "",
                                            "",
                                            "",
                                            List.of(new LineageNameMatchDO("APP", "S", "T", "ID")),
                                            0,
                                            20);

                            assertEquals(
                                    List.of("column:" + reference),
                                    session.search(fieldName).items().stream()
                                            .map(LineageProjectionRecordDO::id)
                                            .toList());

                            var identity =
                                    new LineageNodeSearchDO(
                                            "", "table", "", "S", "all", "", "", "app", "T", "",
                                            List.of(), 0, 20);

                            assertEquals(1, session.search(identity).total());

                            return null;
                        });
    }

    @Test
    public void testSearchesBeforePagingAndCountsRelatedFieldsInDatabase() throws Exception {

        var fixture = fixture();

        reader(fixture.source(), 10000, 16 * 1024 * 1024)
                .read(
                        null,
                        session -> {
                            for (String kind : List.of("all", "table", "column", "constant")) {
                                for (String status : List.of("all", "defined", "external")) {

                                    for (String q : List.of("", "s.b", "%", "_", "x' OR 1=1 --")) {
                                        for (int offset : List.of(0, 2, 100)) {

                                            var search =
                                                    new LineageNodeSearchDO(
                                                            q, kind, "", "", status, "", "", "", "",
                                                            "", List.of(), offset, 2);

                                            var actual = session.search(search);

                                            var expected =
                                                    fixture.graph()
                                                            .search(
                                                                    new LineageNodeFilterDO(
                                                                            "", kind, "", status,
                                                                            ""),
                                                                    offset,
                                                                    2,
                                                                    "",
                                                                    null,
                                                                    id ->
                                                                            com.icbc.val.domain
                                                                                    .model.lineage
                                                                                    .catalog
                                                                                    .DqcMetadataCatalog
                                                                                    .disabled()
                                                                                    .matches(
                                                                                            fixture.graph()
                                                                                                    .node(
                                                                                                            id),
                                                                                            q));

                                            assertEquals(
                                                    ((Number) expected.get("total")).longValue(),
                                                    actual.total());

                                            assertEquals(
                                                    ((List<Map<String, Object>>)
                                                                    expected.get("items"))
                                                            .stream()
                                                                    .map(row -> row.get("id"))
                                                                    .toList(),
                                                    actual.items().stream()
                                                            .map(LineageProjectionRecordDO::id)
                                                            .toList());
                                        }
                                    }
                                }
                            }

                            assertEquals(
                                    1,
                                    session.search(
                                                    new LineageNodeSearchDO(
                                                            "",
                                                            "column",
                                                            "S",
                                                            "S",
                                                            "defined",
                                                            "table:S.B",
                                                            "east",
                                                            "",
                                                            "ID",
                                                            "",
                                                            List.of(),
                                                            0,
                                                            20))
                                            .total());

                            assertEquals(1, session.relatedFieldCount("table:S.A"));

                            assertEquals(1, session.relatedFieldCount("table:S.C"));

                            assertEquals(0, session.relatedFieldCount("table:missing"));

                            assertThrows(
                                    IllegalArgumentException.class,
                                    () -> session.relatedFieldCount("column:S.B::ID"));

                            return null;
                        });
    }

    @Test
    public void testReadsGlobalMetricsAndValueEdgesWithoutDefinitionPayloads() throws Exception {

        Fixture fixture = fixture();

        var reader = reader(fixture.source(), 10000, 16 * 1024 * 1024);

        reader.read(
                null,
                session -> {
                    var ids =
                            fixture.graph().entityRecords().stream()
                                    .map(row -> String.valueOf(row.get("id")))
                                    .toList();

                    var json = new ObjectMapper();

                    for (var row : session.nodes(ids)) {

                        try {
                            assertEquals(
                                    json.readTree(
                                            json.writeValueAsBytes(fixture.graph().node(row.id()))),
                                    json.readTree(json.writeValueAsBytes(row.detail())));
                        } catch (java.io.IOException failure) {
                            throw new AssertionError(failure);
                        }
                    }

                    assertEquals(List.of(), session.nodes(List.of("missing")));

                    assertThrows(IllegalArgumentException.class, () -> session.nodes(List.of()));

                    return null;
                });

        assertFalse(
                fixture.sql().stream()
                        .anyMatch(
                                sql ->
                                        sql.contains("payloads")
                                                || sql.contains("FROM \"derivations\"")));

        var valueFixture =
                fixture(
                        List.of(
                                document(
                                        "a",
                                        "S.A::ID",
                                        List.of(LineageSource.column("S.C::ID", "p"))),
                                document(
                                        "b",
                                        "S.B::ID",
                                        List.of(
                                                LineageSource.column("S.A::ID", "p"),
                                                LineageSource.column("S.A::ID", "filter"))),
                                document(
                                        "c",
                                        "S.C::ID",
                                        List.of(
                                                LineageSource.column("S.B::ID", "p"),
                                                LineageSource.column("S.C::ID", "filter")))),
                        relation -> !relation.get("path").equals("filter"));

        reader(valueFixture.source(), 1000, 1024 * 1024)
                .read(
                        null,
                        session -> {
                            var both =
                                    session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("column:S.B::ID"),
                                                    "column",
                                                    "both",
                                                    true,
                                                    true,
                                                    0,
                                                    200,
                                                    true));

                            assertEquals(2, both.total());

                            assertEquals(2, both.items().get(0).evidenceCount());

                            var self =
                                    session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("column:S.C::ID"),
                                                    "column",
                                                    "both",
                                                    true,
                                                    true,
                                                    0,
                                                    200,
                                                    true));

                            assertTrue(
                                    self.items().stream()
                                            .noneMatch(row -> row.source().equals(row.target())));

                            for (var row :
                                    session.nodes(
                                            List.of(
                                                    "table:S.A",
                                                    "column:S.B::ID",
                                                    "column:S.C::ID"))) {

                                assertTrue((Boolean) row.detail().get("multi_node_cycle"));
                            }

                            return null;
                        });
    }

    @Test
    public void testReadsBothDirectionsAcrossDocumentsWithStablePagesAndNoPayloads()
            throws Exception {

        Fixture fixture = fixture();

        var reader = reader(fixture.source(), 1000, 1024 * 1024);

        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException.class,
                () -> reader.read(null, LineageReadRepository.ReadSession::mapped));

        reader.read(
                fixture.revision(),
                session -> {
                    assertEquals(fixture.revision(), session.revision());

                    var both =
                            session.neighbors(
                                    new LineageNeighborQueryDO(
                                            List.of("table:S.B"), "table", "both", false, 0, 20));

                    assertEquals(
                            List.of(
                                    new LineageNeighborDO("table:S.A", "table:S.B", 2),
                                    new LineageNeighborDO("table:S.B", "table:S.C", 1)),
                            both.items());

                    var last =
                            session.neighbors(
                                    new LineageNeighborQueryDO(
                                            List.of("table:S.B"), "table", "both", false, 1, 1));

                    assertEquals(2, last.total());

                    assertEquals(List.of(both.items().get(1)), last.items());

                    var empty =
                            session.neighbors(
                                    new LineageNeighborQueryDO(
                                            List.of("table:S.B"), "table", "both", false, 50, 10));

                    assertEquals(2, empty.total());

                    assertTrue(empty.items().isEmpty());

                    assertEquals(
                            1,
                            session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("column:S.B::ID"),
                                                    "column",
                                                    "upstream",
                                                    false,
                                                    0,
                                                    20))
                                    .total());

                    assertEquals(
                            1,
                            session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("table:S.B"),
                                                    "table",
                                                    "downstream",
                                                    false,
                                                    0,
                                                    20))
                                    .total());

                    assertEquals(
                            1,
                            session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("column:S.A::ID"),
                                                    "column",
                                                    "upstream",
                                                    true,
                                                    0,
                                                    20))
                                    .total());

                    assertEquals(
                            0,
                            session.neighbors(
                                            new LineageNeighborQueryDO(
                                                    List.of("column:S.A::ID"),
                                                    "column",
                                                    "upstream",
                                                    false,
                                                    0,
                                                    20))
                                    .total());

                    var self =
                            session.neighbors(
                                    new LineageNeighborQueryDO(
                                            List.of("column:S.C::ID"),
                                            "column",
                                            "both",
                                            false,
                                            true,
                                            0,
                                            20));

                    assertEquals(2, self.total());

                    assertTrue(
                            self.items()
                                    .contains(
                                            new LineageNeighborDO(
                                                    "column:S.C::ID", "column:S.C::ID", 1)));

                    var batched =
                            session.neighbors(
                                    new LineageNeighborQueryDO(
                                            List.of("table:S.A", "table:S.B"),
                                            "table",
                                            "both",
                                            false,
                                            0,
                                            20));

                    assertEquals(2, batched.total());

                    assertEquals(2, batched.items().get(0).evidenceCount());

                    var fields =
                            session.projections(
                                    new LineageProjectionQueryDO(
                                            LineageProjectionQueryDO.Kind.NODE,
                                            null,
                                            "table:S.B",
                                            null,
                                            null,
                                            0,
                                            20));

                    assertEquals(1, fields.total());

                    assertEquals("column:S.B::ID", fields.items().get(0).id());

                    var definitions =
                            session.projections(
                                    new LineageProjectionQueryDO(
                                            LineageProjectionQueryDO.Kind.DEFINITION,
                                            null,
                                            null,
                                            null,
                                            List.of("column:S.B::ID"),
                                            0,
                                            20));

                    assertEquals(1, definitions.total());

                    assertEquals("b", definitions.items().get(0).detail().get("document"));

                    var relations =
                            session.projections(
                                    new LineageProjectionQueryDO(
                                            LineageProjectionQueryDO.Kind.RELATION,
                                            null,
                                            null,
                                            List.of("column:S.A::ID"),
                                            List.of("column:S.B::ID"),
                                            0,
                                            1));

                    assertEquals(2, relations.total());

                    assertEquals(1, relations.items().size());

                    assertEquals("b", relations.items().get(0).detail().get("document"));

                    var missing =
                            session.projections(
                                    new LineageProjectionQueryDO(
                                            LineageProjectionQueryDO.Kind.NODE,
                                            List.of("x' OR 1=1 --"),
                                            null,
                                            null,
                                            null,
                                            0,
                                            20));

                    assertEquals(0, missing.total());

                    assertTrue(missing.items().isEmpty());

                    return null;
                });

        assertFalse(fixture.sql().stream().anyMatch(sql -> sql.toLowerCase().contains("payloads")));

        String querySql =
                fixture.sql().stream()
                        .filter(sql -> sql.contains("UNION") && sql.contains("COUNT(*) FROM"))
                        .findFirst()
                        .orElseThrow();

        List<String> plan = new ArrayList<>();

        try (var connection = fixture.source().getConnection();
                var statement = connection.prepareStatement("EXPLAIN QUERY PLAN " + querySql)) {

            statement.setString(1, "table:S.B");
            statement.setString(2, "table:S.B");

            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    plan.add(rows.getString("detail"));
                }
            }
        }

        assertTrue(
                plan.toString(),
                plan.stream().anyMatch(row -> row.contains("idx_relations_source")));

        assertTrue(
                plan.toString(),
                plan.stream().anyMatch(row -> row.contains("idx_relations_target")));
    }

    @Test
    public void testPinsOnePublicationAcrossConcurrentCommitAndRejectsOldRequestedVersion()
            throws Exception {

        Fixture fixture = fixture();

        var reader = reader(fixture.source(), 1000, 1024 * 1024);

        var query =
                new LineageProjectionQueryDO(
                        LineageProjectionQueryDO.Kind.NODE,
                        List.of("table:S.B"),
                        null,
                        null,
                        null,
                        0,
                        10);

        reader.read(
                fixture.revision(),
                session -> {
                    var before = session.projections(query);

                    try (var connection = fixture.source().getConnection();
                            var statement = connection.createStatement()) {

                        connection.setAutoCommit(false);

                        statement.executeUpdate(
                                "UPDATE entities SET detail='{\"changed\":true}' WHERE id='table:S.B'");

                        statement.executeUpdate(
                                "UPDATE data_state SET revision=revision+1,publication_id='next-publication' WHERE id=1");

                        connection.commit();

                    } catch (SQLException exception) {
                        throw new RuntimeException(exception);
                    }

                    assertEquals(before, session.projections(query));

                    assertEquals(fixture.revision(), session.revision());

                    return null;
                });

        assertThrows(
                LineageReadVersionException.class,
                () -> reader.read(fixture.revision(), session -> session.projections(query)));

        assertTrue((Boolean) reader.read(
                        null,
                        session ->
                                session.projections(query).items().get(0).detail().get("changed")));

        assertEquals(
                fixture.revision().revision() + 1,
                reader.read(null, LineageReadRepository.ReadSession::revision).revision());
    }

    @Test
    public void testEnforcesBudgetsBeforeLoadingLargeDetailsAndClosesReadSessions()
            throws Exception {

        Fixture fixture = fixture();

        var reader = reader(fixture.source(), 1000, 1);

        var query =
                new LineageProjectionQueryDO(
                        LineageProjectionQueryDO.Kind.NODE,
                        List.of("table:S.B"),
                        null,
                        null,
                        null,
                        0,
                        10);

        assertThrows(
                LineageReadLimitException.class,
                () -> reader.read(null, session -> session.projections(query)));

        assertFalse(
                fixture.sql().stream()
                        .anyMatch(
                                sql ->
                                        sql.replaceAll("\\s+", " ")
                                                .contains("SELECT id,detail,0 AS bytes")));

        var limited = reader(fixture.source(), 1, 1024 * 1024);

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        limited.read(
                                null,
                                session -> {
                                    session.projections(query);

                                    return session.projections(query);
                                }));

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        limited.read(
                                null,
                                session ->
                                        session.neighbors(
                                                new LineageNeighborQueryDO(
                                                        List.of("table:S.B"),
                                                        "table",
                                                        "both",
                                                        false,
                                                        0,
                                                        20))));

        var normal = reader(fixture.source(), 1000, 1024 * 1024);

        AtomicReference<LineageReadRepository.ReadSession> escaped = new AtomicReference<>();

        assertThrows(
                IllegalStateException.class,
                () ->
                        normal.read(
                                null,
                                session -> {
                                    escaped.set(session);

                                    throw new IllegalStateException("cancel query");
                                }));

        assertThrows(IllegalStateException.class, () -> escaped.get().projections(query));

        var escapedGraph =
                normal.read(
                        null,
                        session -> {
                            var graph =
                                    new com.icbc.val.domain.model.lineage.graph.LineageReadGraph(
                                            session, false);

                            graph.node("table:S.B");

                            return graph;
                        });

        assertThrows(IllegalStateException.class, () -> escapedGraph.node("table:S.B"));

        normal.read(
                null,
                session -> {
                    AtomicReference<Throwable> failure = new AtomicReference<>();

                    Thread other =
                            new Thread(
                                    () -> {
                                        try {
                                            session.revision();
                                        } catch (Throwable error) {
                                            failure.set(error);
                                        }
                                    });

                    other.start();

                    try {
                        other.join();
                    } catch (InterruptedException exception) {
                        throw new RuntimeException(exception);
                    }

                    assertTrue(failure.get() instanceof IllegalStateException);

                    assertEquals(1, session.projections(query).total());

                    return null;
                });
    }

    @Test
    public void testRejectsCorruptRowsAndUnsafeConfiguration() throws Exception {

        Fixture fixture = fixture();

        var sessions = LineageLocalMyBatis.sessions(fixture.source());

        var transactions = new DataSourceTransactionManager(fixture.source());

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageReadRepositoryImpl(
                                fixture.source(),
                                sessions,
                                transactions,
                                "other",
                                "",
                                "",
                                new LineageReadLimitsDO(1, 1, 30)));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageReadRepositoryImpl(
                                fixture.source(),
                                sessions,
                                transactions,
                                "gaussdb",
                                "x;drop table y",
                                "",
                                new LineageReadLimitsDO(1, 1, 30)));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageReadRepositoryImpl(
                                fixture.source(),
                                sessions,
                                transactions,
                                "sqlite",
                                "",
                                "x;",
                                new LineageReadLimitsDO(1, 1, 30)));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageReadRepositoryImpl(
                                new SQLiteDataSource(),
                                sessions,
                                transactions,
                                "sqlite",
                                "",
                                "",
                                new LineageReadLimitsDO(1, 1, 30)));

        new LineageReadRepositoryImpl(
                fixture.source(),
                sessions,
                transactions,
                "gaussdb",
                "safe_schema",
                "lineage_",
                new LineageReadLimitsDO(1, 1, 30));

        try (var connection = fixture.source().getConnection();
                var statement = connection.createStatement()) {

            statement.executeUpdate("UPDATE entities SET detail='broken' WHERE id='table:S.B'");
        }

        var reader = reader(fixture.source(), 1000, 1024 * 1024);

        assertThrows(
                LineageStorageException.class,
                () ->
                        reader.read(
                                null,
                                session ->
                                        session.projections(
                                                new LineageProjectionQueryDO(
                                                        LineageProjectionQueryDO.Kind.NODE,
                                                        List.of("table:S.B"),
                                                        null,
                                                        null,
                                                        null,
                                                        0,
                                                        10))));

        try (var connection = fixture.source().getConnection();
                var statement = connection.createStatement()) {

            statement.executeUpdate("DELETE FROM data_state");
        }

        assertThrows(
                LineageStorageException.class,
                () -> reader.read(null, LineageReadRepository.ReadSession::revision));
    }

    private LineageReadRepositoryImpl reader(DataSource source, int rows, long bytes) {

        return new LineageReadRepositoryImpl(
                source,
                LineageLocalMyBatis.sessions(source),
                new DataSourceTransactionManager(source),
                "sqlite",
                "",
                "",
                new LineageReadLimitsDO(rows, bytes, 30));
    }

    @Test
    public void testDocumentBudgetsProtectPayloadsAndShareTheReadSession() throws Exception {

        var fixture = fixture();
        var query = new LineageDocumentQueryDO("", "", "", 0, 2);

        var normal = reader(fixture.source(), 1000, 1024 * 1024);

        var escaped = new AtomicReference<LineageReadRepository.ReadSession>();

        normal.read(
                fixture.revision(),
                session -> {
                    escaped.set(session);
                    var page = session.documents(query);

                    assertEquals(4, page.total());
                    assertEquals(4, page.allTotal());
                    assertEquals(2, page.items().size());

                    assertEquals(4, session.legacyDocumentCount());

                    assertTrue(session.document("a", true).detail().containsKey("content"));

                    assertTrue(session.document("a", false).detail().containsKey("manifest"));

                    assertThrows(
                            IllegalArgumentException.class, () -> session.document(null, true));

                    assertThrows(
                            IllegalArgumentException.class,
                            () -> session.document("missing", false));

                    assertTrue(
                            session.documents(new LineageDocumentQueryDO("", "", "", 100, 1))
                                    .items()
                                    .isEmpty());

                    return null;
                });

        assertThrows(IllegalStateException.class, () -> escaped.get().documents(query));

        assertThrows(IllegalStateException.class, () -> escaped.get().document("a", true));

        assertThrows(IllegalStateException.class, () -> escaped.get().legacyDocumentCount());

        fixture.sql().clear();

        var small = reader(fixture.source(), 1000, 1);

        assertThrows(
                LineageReadLimitException.class,
                () -> small.read(null, session -> session.document("a", true)));

        assertFalse(
                fixture.sql().stream()
                        .anyMatch(
                                sql ->
                                        sql.replaceAll("\\s+", " ")
                                                .contains("d.updated_at,p.data,")));

        var bounded = reader(fixture.source(), 2, 1024 * 1024);

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        bounded.read(
                                null,
                                session -> {
                                    session.document("a", true);
                                    session.document("b", true);
                                    return session.document("c", false);
                                }));

        assertThrows(
                LineageReadLimitException.class,
                () -> bounded.read(null, session -> session.documents(query)));
    }

    @Test
    public void testDocumentListSkipsLargePayloadsAndDetailRejectsCorruptionBeforeParsing()
            throws Exception {

        var fixture = fixture();

        try (var c = fixture.source().getConnection();
                var s = c.createStatement()) {

            s.executeUpdate(
                    "UPDATE payloads SET data=CAST('broken'||printf('%100000s',' ') AS BLOB) WHERE key LIKE 'original:a:%'");
        }

        var normal = reader(fixture.source(), 1000, 1024 * 1024);

        assertEquals(
                4,
                normal.read(null, s -> s.documents(new LineageDocumentQueryDO("", "", "", 0, 2)))
                        .total());

        assertThrows(
                LineageReadLimitException.class,
                () -> reader(fixture.source(), 1000, 1000).read(null, s -> s.document("a", true)));

        assertThrows(
                LineageStorageException.class, () -> normal.read(null, s -> s.document("a", true)));

        // The normalized detail does not read the corrupt original payload.

        assertTrue(normal.read(null, s -> s.document("a", false)).detail().containsKey("manifest"));

        try (var c = fixture.source().getConnection();
                var s = c.createStatement()) {

            s.execute("PRAGMA foreign_keys=OFF");

            s.executeUpdate("UPDATE documents SET original_key='missing' WHERE id='a'");
        }

        assertThrows(
                LineageStorageException.class, () -> normal.read(null, s -> s.document("a", true)));
    }

    private Fixture fixture() throws Exception {

        return fixture(
                List.of(
                        document("a", "S.A::ID", List.of(LineageSource.constant("1", "p"))),
                        document(
                                "b",
                                "S.B::ID",
                                List.of(
                                        LineageSource.column("S.A::ID", "p"),
                                        LineageSource.column("S.A::ID", "q"))),
                        document(
                                "c",
                                "S.C::ID",
                                List.of(
                                        LineageSource.column("S.B::ID", "p"),
                                        LineageSource.column("S.C::ID", "q"))),
                        document(
                                "unrelated",
                                "Q.Z::ID",
                                List.of(LineageSource.column("Q.Y::ID", "p")))),
                relation -> true);
    }

    @Test
    public void testPreparationReadsOnlySelectedCandidatesAndPreservesSnapshotTokenBytes()
            throws Exception {

        var fixture = fixture();
        var normal = reader(fixture.source(), 1000, 1024 * 1024);

        var escaped = new AtomicReference<LineageReadRepository.ReadSession>();

        normal.read(
                fixture.revision(),
                session -> {
                    escaped.set(session);

                    assertTrue(session.storedDocuments(List.of()).isEmpty());

                    assertEquals(
                            List.of("a", "b"),
                            session.storedDocuments(List.of("b", "missing", "a", "b")).stream()
                                    .map(LineageStoredDocumentDO::id)
                                    .toList());

                    assertEquals(
                            List.of("a", "b"),
                            session
                                    .documentMatches(
                                            new LineageDocumentMatchDO(
                                                    LineageDocumentMatchDO.Kind.NAME,
                                                    "east",
                                                    "dir/A.JSON",
                                                    "unused",
                                                    "b"))
                                    .stream()
                                    .map(LineageStoredDocumentDO::id)
                                    .toList());

                    assertEquals(
                            List.of("a"),
                            session
                                    .documentMatches(
                                            new LineageDocumentMatchDO(
                                                    LineageDocumentMatchDO.Kind.LEGACY,
                                                    "EAST",
                                                    "dir\\A.JSON",
                                                    "path/A.SQL",
                                                    ""))
                                    .stream()
                                    .map(LineageStoredDocumentDO::id)
                                    .toList());

                    assertTrue(
                            session.documentMatches(
                                            new LineageDocumentMatchDO(
                                                    LineageDocumentMatchDO.Kind.LEGACY,
                                                    "east",
                                                    "a.json",
                                                    "other.sql",
                                                    ""))
                                    .isEmpty());

                    String input = "a\0hash\nb\0hash\nc\0hash\nunrelated\0hash";

                    for (String prefix : List.of("", "std\na\0hash")) {
                        assertEquals(
                                com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(
                                        prefix.isEmpty() ? input : prefix + "\n" + input),
                                session.documentFingerprint(prefix));
                    }

                    assertEquals(
                            session.documentFingerprint(""), session.documentFingerprint(null));

                    assertThrows(
                            IllegalArgumentException.class, () -> session.storedDocuments(null));

                    assertThrows(
                            IllegalArgumentException.class,
                            () -> session.storedDocuments(List.of("")));

                    return null;
                });

        assertThrows(
                IllegalStateException.class, () -> escaped.get().storedDocuments(List.of("a")));

        assertThrows(
                IllegalStateException.class,
                () ->
                        escaped.get()
                                .documentMatches(
                                        new LineageDocumentMatchDO(
                                                LineageDocumentMatchDO.Kind.NAME,
                                                "east",
                                                "a.json",
                                                "a.sql",
                                                "")));

        assertThrows(IllegalStateException.class, () -> escaped.get().documentFingerprint(""));

        var empty = fixture(List.of(), row -> true);

        assertEquals(
                com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(""),
                reader(empty.source(), 10, 1000).read(null, s -> s.documentFingerprint("")));

        var unicode =
                fixture(
                        List.of(
                                document("\ue000", "S.A::X", List.of()),
                                document("\ud83d\ude00", "S.B::X", List.of())),
                        row -> true);

        assertEquals(
                com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(
                        "\ud83d\ude00\0hash\n\ue000\0hash"),
                reader(unicode.source(), 10, 1000).read(null, s -> s.documentFingerprint("")));

        var independent =
                fixture(
                        List.of(
                                new LineageDocumentDO(
                                        "1.0",
                                        "east:independent:generated",
                                        "same.sql",
                                        List.of(),
                                        Map.of()),
                                new LineageDocumentDO(
                                        "1.0",
                                        "east:legacy:INDEPENDENT:filename",
                                        "same.sql",
                                        List.of(),
                                        Map.of())),
                        row -> true);

        try (var c = independent.source().getConnection();
                var s = c.createStatement()) {
            s.executeUpdate("UPDATE documents SET filename='same.json'");
        }

        assertEquals(
                List.of("east:legacy:INDEPENDENT:filename"),
                reader(independent.source(), 1000, 1024 * 1024)
                        .read(
                                null,
                                s ->
                                        s
                                                .documentMatches(
                                                        new LineageDocumentMatchDO(
                                                                LineageDocumentMatchDO.Kind.LEGACY,
                                                                "east",
                                                                "same.json",
                                                                "same.sql",
                                                                ""))
                                                .stream()
                                                .map(LineageStoredDocumentDO::id)
                                                .toList()));
    }

    @Test
    public void testPreparationRejectsPayloadAndCandidateLimitsBeforeFetchingPayloadRows()
            throws Exception {

        var fixture = fixture();

        try (var c = fixture.source().getConnection();
                var s = c.createStatement()) {

            s.executeUpdate(
                    "UPDATE payloads SET data=CAST('broken'||printf('%100000s',' ') AS BLOB) WHERE key LIKE 'original:a:%'");
        }

        var limited = reader(fixture.source(), 1000, 1000);

        assertThrows(
                LineageReadLimitException.class,
                () -> limited.read(null, s -> s.storedDocuments(List.of("a"))));

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        limited.read(
                                null,
                                s ->
                                        s.documentMatches(
                                                new LineageDocumentMatchDO(
                                                        LineageDocumentMatchDO.Kind.NAME,
                                                        "east",
                                                        "a.json",
                                                        "a.sql",
                                                        ""))));

        assertFalse(fixture.sql().stream().anyMatch(sql -> sql.contains("o.data AS original")));

        assertNotNull(limited.read(null, s -> s.documentFingerprint("")));

        assertThrows(
                LineageStorageException.class,
                () ->
                        reader(fixture.source(), 1000, 1024 * 1024)
                                .read(null, s -> s.storedDocuments(List.of("a"))));

        var rows = new ArrayList<LineageDocumentDO>();

        for (int i = 0; i < 201; i++) {
            rows.add(document("d" + i, "S.T" + i + "::X", List.of()));
        }

        var many = fixture(rows, row -> true);

        try (var c = many.source().getConnection();
                var s = c.createStatement()) {
            s.executeUpdate("UPDATE documents SET filename='same.json'");
        }

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(many.source(), 1000, 1024 * 1024)
                                .read(
                                        null,
                                        s ->
                                                s.documentMatches(
                                                        new LineageDocumentMatchDO(
                                                                LineageDocumentMatchDO.Kind.NAME,
                                                                "east",
                                                                "same.json",
                                                                "",
                                                                ""))));

        assertFalse(many.sql().stream().anyMatch(sql -> sql.contains("o.data AS original")));

        many.sql().clear();

        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(many.source(), 200, 1024 * 1024)
                                .read(null, s -> s.documentFingerprint("")));

        assertFalse(
                many.sql().stream()
                        .anyMatch(
                                sql ->
                                        sql.replaceAll("\\s+", " ")
                                                .contains("SELECT id,hash FROM")));
    }

    private Fixture fixture(
            List<LineageDocumentDO> documents,
            com.icbc.val.domain.model.lineage.graph.ValueLineageDecider decider)
            throws Exception {

        var source = new SQLiteDataSource();

        source.setUrl("jdbc:sqlite:" + temporary.newFile().toPath().toAbsolutePath());

        try (var connection = source.getConnection();
                var statement = connection.createStatement()) {

            statement.execute("PRAGMA journal_mode=WAL");
        }

        var repository = LineageLocalStorage.open(source, "sqlite", "");

        var json = new ObjectMapper();

        var stored = new ArrayList<LineageStoredDocumentDO>();

        for (var document : documents) {
            stored.add(
                    new LineageStoredDocumentDO(
                            document.datasetId(),
                            "east",
                            document.datasetId() + ".json",
                            "hash",
                            json.readTree("{}"),
                            document,
                            List.of(),
                            Instant.now()));
        }

        var graph = new LineageGraph(documents, List.of(), decider);

        repository.replaceAll(stored, graph);

        List<String> sql = new ArrayList<>();

        DataSource traced =
                new DelegatingDataSource(source) {

                    @Override
                    public Connection getConnection() throws SQLException {

                        Connection connection = super.getConnection();

                        return (Connection)
                                Proxy.newProxyInstance(
                                        Connection.class.getClassLoader(),
                                        new Class<?>[] {Connection.class},
                                        (proxy, method, args) -> {
                                            if ("prepareStatement".equals(method.getName())) {
                                                sql.add(String.valueOf(args[0]));
                                            }

                                            try {
                                                return method.invoke(connection, args);
                                            } catch (InvocationTargetException failure) {
                                                throw failure.getCause();
                                            }
                                        });
                    }
                };

        return new Fixture(traced, repository.revision(), sql, graph);
    }

    private LineageDocumentDO document(String id, String target, List<LineageSource> sources) {

        return new LineageDocumentDO(
                "1.0",
                id,
                id + ".sql",
                List.of(new Derivation(target, sources, Map.of(), Map.of())),
                Map.of("business_line", "east"));
    }

    private record Fixture(
            DataSource source, DatabaseRevision revision, List<String> sql, LineageGraph graph) {}
}
