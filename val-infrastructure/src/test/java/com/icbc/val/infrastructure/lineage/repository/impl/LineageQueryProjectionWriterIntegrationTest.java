package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.infrastructure.lineage.local.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;

import static org.junit.Assert.*;

public class LineageQueryProjectionWriterIntegrationTest extends QueryProjectionFixture {
    @Test
    public void testApplicationMovePreservesMatchingRowsAndRepairsChangedProjection() throws Exception {
        publish();
        var tables = List.of("query_nodes", "query_aliases", "query_edges");
        for (String table : tables) {
            execute("CREATE TABLE expected_" + table + " AS SELECT * FROM " + table);
            assertTrue(countRows(table) > 0);
        }
        execute("UPDATE query_aliases SET canonical='stale' WHERE id=(SELECT min(id) FROM query_aliases)");
        execute("DELETE FROM query_nodes WHERE id=(SELECT min(id) FROM query_nodes)");
        execute("INSERT INTO query_aliases VALUES ('obsolete','gone')");
        execute("CREATE TRIGGER preserve_edges BEFORE DELETE ON query_edges BEGIN SELECT RAISE(ABORT,'unchanged edge rewritten'); END");
        var lease = repository.acquireWrite("move", 120000);
        try {
            var previous = repository.revision();
            var changes = new LineageDocumentChangesDO(List.of(), List.of(), true);
            execute("CREATE TRIGGER fail_alias BEFORE INSERT ON query_aliases BEGIN SELECT RAISE(ABORT,'interrupt move'); END");
            assertThrows(com.icbc.val.common.exception.LineageStorageException.class,
                    () -> repository.applyChanges(changes, raw, ignored -> {}, lease, previous, mapped, () -> {}));
            assertEquals(previous, repository.revision());
            assertEquals(1, countRows("query_aliases WHERE id='obsolete'"));
            assertEquals(countRows("expected_query_nodes") - 1, countRows("query_nodes"));
            execute("DROP TRIGGER fail_alias");
            var next = repository.applyChanges(changes, raw, ignored -> {}, lease, previous, mapped, () -> {});
            assertTrue(next.revision() > previous.revision());
            for (String table : tables) {
                assertEquals(0, countRows("(SELECT * FROM " + table + " EXCEPT SELECT * FROM expected_" + table + ")"));
                assertEquals(0, countRows("(SELECT * FROM expected_" + table + " EXCEPT SELECT * FROM " + table + ")"));
            }
        } finally {
            repository.releaseWrite(lease);
        }
    }

    private long countRows(String relation) throws Exception {
        try (var connection = source.getConnection(); var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT count(*) FROM " + relation)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    @Test
    public void testBoundedReadsMatchGlobalMappingAndDoNotUseOriginalPayloads() throws Exception {
        var reads = reader(10000, 16 * 1024 * 1024);
        assertThrows(LineageReadProjectionException.class, () -> reads.read(null, s -> s.mapped()));
        publish();
        assertFalse((Boolean) raw.node("table:S.B").get("multi_node_cycle"));
        assertTrue((Boolean) mapped.node("table:S.B").get("multi_node_cycle"));
        var escaped = new AtomicReference<LineageReadRepository.ReadSession>();
        reads.read(
                null,
                s -> {
                    var view = s.mapped();
                    escaped.set(view);
                    assertSame(view, view.mapped());
                    assertEquals(s.revision(), view.revision());
                    assertEquals("table:S.B", view.resolve("table:S.A"));
                    assertEquals("column:S.A::MISSING", view.resolve("column:S.A::MISSING"));
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> view.resolve("column:S.B::MISSING"));
                    for (var row :
                            view.nodes(
                                    mapped.streamQueryNodes()
                                            .map(v -> (String) v.get("id"))
                                            .toList())) {
                        same(mapped.node(row.id()), row.detail());
                    }
                    assertEquals(List.of(), view.nodes(List.of("missing")));
                    assertThrows(IllegalArgumentException.class, () -> view.nodes(List.of()));
                    assertThrows(
                            IllegalArgumentException.class,
                            () ->
                                    view.projections(
                                            new LineageProjectionQueryDO(
                                                    LineageProjectionQueryDO.Kind.DEFINITION,
                                                    List.of("x"),
                                                    null,
                                                    null,
                                                    null,
                                                    0,
                                                    1)));
                    assertThrows(
                            IllegalStateException.class,
                            () -> view.edgeMetadata("table", "x", "y"));
                    assertTrue(view.relatedFieldCount("table:S.A") > 0);
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> view.relatedFieldCount("column:S.B::ID"));
                    for (String direction : List.of("upstream", "downstream", "both")) {
                        for (boolean value : List.of(false, true)) {
                            var q =
                                    new LineageNeighborQueryDO(
                                            List.of("column:S.B::ID"),
                                            "column",
                                            direction,
                                            false,
                                            false,
                                            0,
                                            10,
                                            value);
                            assertTrue(view.neighbors(q).total() > 0);
                        }
                    }
                    return null;
                });
        assertThrows(IllegalStateException.class, () -> escaped.get().resolve("table:S.A"));
        assertThrows(IllegalStateException.class, () -> escaped.get().mapped());
        assertThrows(
                IllegalStateException.class, () -> escaped.get().edgeMetadata("table", "x", "y"));
        assertThrows(
                LineageReadLimitException.class,
                () -> reader(10000, 1).read(null, s -> s.mapped().nodes(List.of("table:S.B"))));
        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(1, 1024 * 1024)
                                .read(
                                        null,
                                        s -> {
                                            s.nodes(List.of("table:S.B"));
                                            return s.mapped().nodes(List.of("table:S.B"));
                                        }));
        // Requests never need original JSON, definitions or relation detail after publication.
        execute("UPDATE payloads SET data=X'00'");
        execute("UPDATE derivations SET detail='broken'");
        execute("UPDATE relations SET detail='broken'");
        for (String root : List.of("table:S.A", "column:S.A::ID", "column:S.A::MISSING")) {
            for (String direction : List.of("upstream", "downstream", "both")) {
                for (int depth : List.of(0, 1, 4)) {
                    reads.read(
                            null,
                            s -> {
                                var value =
                                        new LineageReadGraph(s.mapped(), root.startsWith("column:"))
                                                .subgraph(root, direction, depth, 8, true, 4, null);
                                var expected =
                                        mapped.subgraph(
                                                root,
                                                direction,
                                                depth,
                                                8,
                                                true,
                                                4,
                                                root.startsWith("column:")
                                                        ? (a, b, d) ->
                                                                mapped.projectedGraph()
                                                                        .valueEdge(a, b)
                                                        : null);
                                decorate(value);
                                same(expected, value);
                                return null;
                            });
                }
            }
        }
    }

    @Test
    public void testSearchPagesKeepChineseNamesAliasesAndEmptyPageCounts() throws Exception {
        publish();
        var reads = reader(10000, 16 * 1024 * 1024);
        for (String q : List.of("", "S.A", "账户", "%", "_", "A' OR 1=1 --")) {
            for (String kind : List.of("all", "table", "column")) {
                for (String status : List.of("all", "defined", "external")) {
                    for (int offset : List.of(0, 2, 100)) {
                        reads.read(
                                null,
                                s -> {
                                    var actual =
                                            s.mapped()
                                                    .search(
                                                            new LineageNodeSearchDO(
                                                                    q, kind, "", "", status, "", "",
                                                                    "", "", "", List.of(), offset,
                                                                    2));
                                    var expected =
                                            mapped.search(
                                                    new LineageNodeFilterDO(
                                                            q, kind, "", status, ""),
                                                    offset,
                                                    2,
                                                    "",
                                                    null);
                                    assertEquals(
                                            ((Number) expected.get("total")).longValue(),
                                            actual.total());
                                    same(
                                            expected.get("items"),
                                            actual.items().stream()
                                                    .map(LineageProjectionRecordDO::detail)
                                                    .toList());
                                    return null;
                                });
                    }
                }
            }
        }
        reads.read(
                null,
                s -> {
                    var v = s.mapped();
                    assertEquals(
                            2,
                            v.search(
                                            new LineageNodeSearchDO(
                                                    "",
                                                    "column",
                                                    "",
                                                    "",
                                                    "all",
                                                    "table:S.A",
                                                    "",
                                                    "",
                                                    "",
                                                    "",
                                                    List.of(),
                                                    0,
                                                    20))
                                    .total());
                    var byOriginalName =
                            new LineageNodeSearchDO(
                                    "", "table", "", "S", "all", "", "", "", "A", "", List.of(),
                                    100, 2);
                    assertEquals(1, v.search(byOriginalName).total());
                    assertTrue(v.search(byOriginalName).items().isEmpty());
                    assertEquals(
                            0,
                            v.search(
                                            new LineageNodeSearchDO(
                                                    "",
                                                    "table",
                                                    "",
                                                    "S",
                                                    "all",
                                                    "",
                                                    "",
                                                    "",
                                                    "A",
                                                    "table:S.A",
                                                    List.of(),
                                                    0,
                                                    2))
                                    .total());
                    assertEquals(
                            "table:S.B",
                            v.search(
                                            new LineageNodeSearchDO(
                                                    "",
                                                    "table",
                                                    "",
                                                    "S",
                                                    "all",
                                                    "",
                                                    "",
                                                    "",
                                                    "A",
                                                    "table:S.B",
                                                    List.of(),
                                                    0,
                                                    2))
                                    .items()
                                    .get(0)
                                    .id());
                    return null;
                });
    }

    @Test
    public void testPublicationIsAtomicAndOldWritersCannotServeStaleProjection() throws Exception {
        publish();
        var before = repository.revision();
        execute(
                "CREATE TRIGGER fail_projection BEFORE INSERT ON query_nodes BEGIN SELECT RAISE(ABORT,'test projection failure'); END");
        var lease = repository.acquireWrite("failure", 120000);
        final var failingLease = lease;
        var original = stored.get(0);
        var changed =
                new LineageStoredDocumentDO(
                        original.id(),
                        original.line(),
                        original.filename(),
                        "changed-hash",
                        original.original(),
                        original.normalized(),
                        original.issues(),
                        Instant.now());
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            repository.applyChanges(
                                    List.of(changed),
                                    List.of(),
                                    raw,
                                    ignored -> {},
                                    failingLease,
                                    before,
                                    mapped));
        } finally {
            repository.releaseWrite(lease);
        }
        assertEquals(before, repository.revision());
        assertNull(repository.committedRevision("failure"));
        assertEquals(original.hash(), repository.loadDocuments().get(0).hash());
        reader(1000, 1024 * 1024).read(before, s -> s.mapped().nodes(List.of("table:S.B")));
        execute("DROP TRIGGER fail_projection");
        lease = repository.acquireWrite("new-publication", 120000);
        final var successfulLease = lease;
        try {
            reader(10000, 16 * 1024 * 1024)
                    .read(
                            before,
                            s -> {
                                var view = s.mapped();
                                var first = view.nodes(List.of("table:S.B"));
                                repository.applyChanges(
                                        List.of(),
                                        List.of(),
                                        raw,
                                        ignored -> {},
                                        successfulLease,
                                        before,
                                        mapped);
                                assertEquals(first, view.nodes(List.of("table:S.B")));
                                assertEquals(before, view.revision());
                                return null;
                            });
        } finally {
            repository.releaseWrite(lease);
        }
        assertNotEquals(before, repository.revision());
        reader(1000, 1024 * 1024).read(null, s -> s.mapped().nodes(List.of("table:S.B")));
        var empty = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        lease = repository.acquireWrite("catalog-publication", 120000);
        try {
            repository.publishCatalog(empty, "test", lease, repository.revision(), mapped);
        } finally {
            repository.releaseWrite(lease);
        }
        reader(1000, 1024 * 1024).read(null, s -> s.mapped().revision());
        repository.replaceAll(
                stored,
                raw); // Previous mode still writes; version guard refuses its stale derived rows.
        assertThrows(
                LineageReadProjectionException.class,
                () -> reader(1000, 1024 * 1024).read(null, s -> s.mapped()));
    }

    @Test
    public void testRecordPagesPreserveEvidenceDefinitionsIssuesAndAggregates() throws Exception {
        publish();
        var reads = reader(10000, 16 * 1024 * 1024);
        var escaped = new AtomicReference<LineageReadRepository.ReadSession>();
        for (String view : List.of("raw", "mapped")) {
            for (String root :
                    List.of(
                            "table:S.OUT",
                            "column:S.C::ID",
                            "column:S.A::MISSING",
                            "table:S.KEEP")) {
                for (String q :
                        List.of(
                                "",
                                "p",
                                "source_display_name",
                                "\"target\"",
                                "configuration_fingerprint",
                                "%",
                                "_",
                                "' OR 1=1 --")) {
                    for (int offset : List.of(0, 1, 100)) {
                        reads.read(
                                null,
                                s -> {
                                    escaped.set(s);
                                    for (var kind :
                                            List.of(
                                                    LineageRecordQueryDO.Kind.EVIDENCE,
                                                    LineageRecordQueryDO.Kind.DEFINITION)) {
                                        var page =
                                                s.records(
                                                        new LineageRecordQueryDO(
                                                                kind, view, root, "", "", q, "", "",
                                                                offset, 1));
                                        java.util.Map<String, Object> expected;
                                        if (kind == LineageRecordQueryDO.Kind.EVIDENCE) {
                                            if ("raw".equals(view)) {
                                                expected = raw.evidence(root, "", "", offset, 1, q);
                                            } else {
                                                expected =
                                                        mapped.evidence(root, "", "", offset, 1, q);
                                            }
                                        } else {
                                            if ("raw".equals(view)) {
                                                expected = raw.definitions(root, offset, 1, q);
                                            } else {
                                                expected = mapped.definitions(root, offset, 1, q);
                                            }
                                        }
                                        same(
                                                expected.get("items"),
                                                page.items().stream()
                                                        .map(LineageProjectionRecordDO::detail)
                                                        .toList());
                                        assertEquals(
                                                ((Number) expected.get("total")).longValue(),
                                                page.total());
                                        assertEquals(
                                                ((Number) expected.get("unfiltered_total"))
                                                        .longValue(),
                                                page.unfilteredTotal());
                                        if (kind == LineageRecordQueryDO.Kind.EVIDENCE) {
                                            assertEquals(
                                                    ((Number) expected.get("direct_upstream"))
                                                            .longValue(),
                                                    page.directUpstream());
                                            assertEquals(
                                                    ((Number) expected.get("direct_downstream"))
                                                            .longValue(),
                                                    page.directDownstream());
                                            assertEquals(
                                                    ((Number) expected.get("internal")).longValue(),
                                                    page.internal());
                                        }
                                    }
                                    return null;
                                });
                    }
                }
            }
            reads.read(
                    null,
                    s -> {
                        var stats =
                                s.records(
                                        new LineageRecordQueryDO(
                                                LineageRecordQueryDO.Kind.STATS,
                                                view,
                                                "",
                                                "",
                                                "",
                                                "",
                                                "",
                                                "",
                                                0,
                                                1));
                        same(
                                "raw".equals(view) ? raw.stats() : mapped.stats(),
                                stats.items().get(0).detail());
                        var issues = "raw".equals(view) ? raw.issues() : mapped.issues();
                        for (String code : List.of("", "cycle", "missing")) {
                            for (String severity : List.of("", "warning", "info")) {
                                var page =
                                        s.records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind.ISSUE,
                                                        view,
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        code,
                                                        severity,
                                                        0,
                                                        200));
                                var expected =
                                        issues.stream()
                                                .filter(
                                                        i ->
                                                                code.isEmpty()
                                                                        || i.code()
                                                                                .equalsIgnoreCase(
                                                                                        code))
                                                .filter(
                                                        i ->
                                                                severity.isEmpty()
                                                                        || i.severity()
                                                                                .name()
                                                                                .equalsIgnoreCase(
                                                                                        severity))
                                                .sorted(Comparator.comparing(LineageIssue::code))
                                                .map(LineageIssue::displayRecord)
                                                .toList();
                                same(
                                        expected,
                                        page.items().stream()
                                                .map(LineageProjectionRecordDO::detail)
                                                .toList());
                                assertEquals(expected.size(), page.total());
                            }
                        }
                        var pair =
                                s.records(
                                        new LineageRecordQueryDO(
                                                LineageRecordQueryDO.Kind.EVIDENCE,
                                                view,
                                                "table:S.OUT",
                                                "table:S.A",
                                                "table:S.OUT",
                                                "",
                                                "",
                                                "",
                                                0,
                                                100));
                        var expected =
                                "raw".equals(view)
                                        ? raw.evidence(
                                                "table:S.OUT",
                                                "table:S.A",
                                                "table:S.OUT",
                                                0,
                                                100,
                                                "")
                                        : mapped.evidence(
                                                "table:S.OUT",
                                                "table:S.A",
                                                "table:S.OUT",
                                                0,
                                                100,
                                                "");
                        same(
                                expected.get("items"),
                                pair.items().stream()
                                        .map(LineageProjectionRecordDO::detail)
                                        .toList());
                        assertThrows(
                                IllegalArgumentException.class,
                                () ->
                                        s.records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind.EVIDENCE,
                                                        view,
                                                        "missing",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        0,
                                                        1)));
                        return null;
                    });
        }
        reads.read(
                null,
                s -> {
                    for (String q : List.of("", "missing", "lost", "%")) {
                        var page =
                                s.mapped()
                                        .records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind.MAPPING_STATUS,
                                                        "mapped",
                                                        "",
                                                        "",
                                                        "",
                                                        q,
                                                        "",
                                                        "",
                                                        0,
                                                        1));
                        var expected = mapped.mappingStatus(q, 0, 1, null);
                        same(
                                expected.get("items"),
                                page.items().stream()
                                        .map(LineageProjectionRecordDO::detail)
                                        .toList());
                        assertEquals(((Number) expected.get("total")).longValue(), page.total());
                    }
                    return null;
                });
        assertThrows(
                IllegalStateException.class,
                () ->
                        escaped.get()
                                .records(
                                        new LineageRecordQueryDO(
                                                LineageRecordQueryDO.Kind.STATS,
                                                "raw",
                                                "",
                                                "",
                                                "",
                                                "",
                                                "",
                                                "",
                                                0,
                                                1)));
    }

    @Test
    public void testRejectsOldFormatAndOversizedRecordPayloadBeforeParsing() throws Exception {
        publish();
        var reads = reader(1000, 1024 * 1024);
        var stats =
                new LineageRecordQueryDO(
                        LineageRecordQueryDO.Kind.STATS, "raw", "", "", "", "", "", "", 0, 1);
        execute("UPDATE query_state SET format_version=1");
        assertThrows(
                LineageReadProjectionException.class,
                () -> reads.read(null, s -> s.records(stats)));
        execute("UPDATE query_state SET format_version=5");
        execute(
                "UPDATE query_records SET detail='"
                        + "x".repeat(20000)
                        + "' WHERE kind='EVIDENCE'");
        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(1000, 2048)
                                .read(
                                        null,
                                        s ->
                                                s.records(
                                                        new LineageRecordQueryDO(
                                                                LineageRecordQueryDO.Kind.EVIDENCE,
                                                                "raw",
                                                                "table:S.OUT",
                                                                "",
                                                                "",
                                                                "",
                                                                "",
                                                                "",
                                                                0,
                                                                1))));
        var empty =
                reader(1000, 2048)
                        .read(
                                null,
                                s ->
                                        s.records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind.EVIDENCE,
                                                        "raw",
                                                        "table:S.OUT",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        100,
                                                        1)));
        assertTrue(empty.total() > 0);
        assertTrue(empty.items().isEmpty());
    }
}
