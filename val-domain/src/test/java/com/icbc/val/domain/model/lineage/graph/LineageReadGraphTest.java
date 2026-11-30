package com.icbc.val.domain.model.lineage.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadGraphTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void testTableSourcesBatchMatchesSnapshotUpstream() {
        var graph = fixture();
        var session = new Session(graph);
        var reads = new LineageReadGraph(session, false);
        var ids = List.of("table:S.A", "table:S.B");
        var sources = reads.tableSources(ids);
        Assert.assertEquals(1, session.adjacencyCalls);
        Assert.assertEquals(2, session.maxBatch);
        Assert.assertTrue(sources.get("table:S.B").contains("table:S.B"));
        for (String id : ids) {
            var actual = new TreeSet<>(sources.get(id));
            actual.remove(id);
            Assert.assertEquals(graph.directNodeIds(id, "upstream"), List.copyOf(actual));
        }
    }

    @Test
    public void testTableSourcesReusesPreviouslyLoadedUpstream() {
        var session = new Session(fixture());
        var reads = new LineageReadGraph(session, false);
        var first = reads.tableSources(List.of("table:S.A", "table:S.A"));
        Assert.assertEquals(1, session.maxBatch);
        Assert.assertEquals(Set.of("table:S.A"), first.keySet());
        Assert.assertEquals(Set.of("table:S.C"), Set.copyOf(first.get("table:S.A")));
        Assert.assertEquals(first, reads.tableSources(List.of("table:S.A")));
        Assert.assertEquals(1, session.adjacencyCalls);
    }

    @Test
    public void testTableSourcesEmptySelectionAvoidsAdjacencyQuery() {
        var session = new Session(fixture());
        var reads = new LineageReadGraph(session, false);
        Assert.assertTrue(reads.tableSources(List.of()).isEmpty());
        Assert.assertEquals(0, session.adjacencyCalls);
    }

    @Test
    public void testSessionDisplaysFallbackNames() {
        var catalog = new com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog(true,
                List.of(new com.icbc.val.domain.model.lineage.catalog.DqcTable("1", "APP", "S", "A", "账户", "", "Y")), List.of());
        var display = new Session(fixture()).display(Map.of("id", "table:@APP@S.A", "qualified_name", "S.A"), catalog);
        Assert.assertEquals("账户", display.get("chinese_name"));
    }

    @Test
    public void testMatchesSnapshotTraversalAcrossDirectionsLimitsConstantsCyclesAndValueEdges() {
        LineageGraph graph = fixture();
        Assert.assertThrows(UnsupportedOperationException.class, () -> new Session(graph).mapped());
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () ->
                        new Session(graph)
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
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () ->
                        new Session(graph)
                                .business(
                                        new LineageBusinessQueryDO(
                                                "raw",
                                                "column:S.A::X",
                                                "label",
                                                LineageBusinessQueryDO.Purpose.FIELD,
                                                "proven")));
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> new Session(graph).businessSummary());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> new Session(graph).businessPlan());
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () ->
                        new Session(graph)
                                .documents(new LineageDocumentQueryDO(null, null, null, 0, 1)));
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> new Session(graph).document("id", true));
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> new Session(graph).legacyDocumentCount());
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> new Session(graph).storedDocuments(List.of("id")));
        var match =
                new LineageDocumentMatchDO(
                        LineageDocumentMatchDO.Kind.LEGACY,
                        "EAST",
                        "dir\\File_%!.JSON",
                        "dir/JOB.SQL",
                        "id");
        Assert.assertEquals("east", match.scopeLower());
        Assert.assertEquals("%/file!_!%!!.json", match.filenamePattern());
        Assert.assertEquals("%/job.sql", match.scriptPattern());
        Assert.assertEquals(
                JSON.valueToTree(
                        Map.of(
                                "kind",
                                "LEGACY",
                                "scope",
                                "EAST",
                                "filename",
                                "file_%!.json",
                                "scriptName",
                                "job.sql",
                                "nativeId",
                                "id")),
                JSON.valueToTree(match));
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> new Session(graph).documentMatches(match));
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> new Session(graph).documentFingerprint(""));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageDocumentMatchDO(null, "east", "f", "s", "id"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageDocumentQueryDO("", "", "x".repeat(201), 0, 1));
        Assert.assertEquals(
                "%!%!_!!%", new LineageDocumentQueryDO("east", "app", "%_!", 0, 1).pattern());
        Assert.assertEquals(
                JSON.valueToTree(
                        Map.of(
                                "line",
                                "EAST",
                                "application",
                                "app",
                                "text",
                                "A",
                                "offset",
                                2,
                                "limit",
                                3)),
                JSON.valueToTree(new LineageDocumentQueryDO("east", "app", " a ", 2, 3)));
        var documentRows = new ArrayList<LineageProjectionRecordDO>();
        var documentPage = new LineageDocumentPageDO(0, 0, 0, documentRows);
        documentRows.add(new LineageProjectionRecordDO("changed", Map.of()));
        Assert.assertTrue(documentPage.items().isEmpty());
        Assert.assertEquals(
                JSON.valueToTree(
                        Map.of("total", 0L, "allTotal", 0L, "offset", 0, "items", List.of())),
                JSON.valueToTree(documentPage));
        for (String root : List.of("table:S.A", "table:S.B", "column:S.A::X", "column:S.B::X")) {
            for (String direction : List.of("upstream", "downstream", "both")) {
                for (int depth : List.of(0, 1, 2, 8)) {
                    for (int count : List.of(1, 2, 20)) {
                        for (int edges : List.of(1, 20)) {
                            for (boolean constants : List.of(false, true)) {
                                boolean valueOnly = root.startsWith("column:");
                                var read = new LineageReadGraph(new Session(graph), valueOnly);
                                equal(
                                        graph.subgraph(
                                                root,
                                                direction,
                                                depth,
                                                count,
                                                constants,
                                                edges,
                                                valueOnly
                                                        ? (s, t, d) -> graph.valueEdge(s, t)
                                                        : null),
                                        read.subgraph(
                                                root, direction, depth, count, constants, edges,
                                                null));
                            }
                        }
                    }
                }
            }
            for (int depth : List.of(0, 1, 8)) {
                for (int count : List.of(1, 2, 20)) {
                    var read = new LineageReadGraph(new Session(graph), false);
                    equal(graph.impact(root, depth, count), read.impact(root, depth, count));
                    equal(graph.associatedTables(root, count), read.associatedTables(root, count));
                }
            }
        }
        var read = new LineageReadGraph(new Session(graph), false);
        equal(
                graph.tablePath("table:S.A", "table:S.C", "downstream", 20),
                read.tablePath("table:S.A", "table:S.C", "downstream", 20));
        equal(
                graph.tablePath("table:S.C", "table:S.A", "upstream", 20),
                read.tablePath("table:S.C", "table:S.A", "upstream", 20));
        Assert.assertThrows(IllegalArgumentException.class, () -> read.node("missing"));
        Assert.assertThrows(IllegalArgumentException.class, () -> read.impact("missing", 2, 10));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> read.tablePath("column:S.A::X", "table:S.B", "downstream", 20));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> read.tablePath("table:S.A", "table:S.A", "downstream", 20));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> read.tablePath("table:S.A", "table:S.C", "downstream", 1));
    }

    @Test
    public void testBatchesFrontiersAndLoadsOnlyReturnedNodeDetails() {
        var definitions = new ArrayList<Derivation>();
        for (int index = 0; index < 620; index++) {
            definitions.add(def("S.B" + index + "::X", "S.ROOT::X"));
        }
        definitions.add(def("OTHER.Z::X", "OTHER.Y::X"));
        var graph =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1", "wide", "wide.sql", definitions, Map.of())),
                        List.of());
        var session = new Session(graph);
        var read = new LineageReadGraph(session, false);
        equal(
                graph.subgraph("table:S.ROOT", "downstream", 1, 1000, false, 5000, null),
                read.subgraph("table:S.ROOT", "downstream", 1, 1000, false, 5000, null));
        Assert.assertEquals(621, session.nodeIds.size());
        Assert.assertFalse(session.nodeIds.stream().anyMatch(id -> id.contains("OTHER")));
        Assert.assertTrue(session.adjacencyCalls < 10);
        Assert.assertTrue(session.maxBatch <= 200);
        Assert.assertTrue(session.maxBatch > 1);
        // Details for nodes beyond the display limit are never materialized.
        var limited = new Session(graph);
        new LineageReadGraph(limited, false)
                .subgraph("table:S.ROOT", "downstream", 1, 2, false, 10, null);
        Assert.assertEquals(2, limited.nodeIds.size());
    }

    private static void equal(Object expected, Object actual) {
        try {
            Assert.assertEquals(
                    JSON.readTree(JSON.writeValueAsBytes(expected)),
                    JSON.readTree(JSON.writeValueAsBytes(actual)));
        } catch (java.io.IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static LineageGraph fixture() {
        var definitions =
                List.of(
                        def("S.A::X", "S.C::X"),
                        def("S.B::X", "S.A::X", "S.A::X", "S.B::X"),
                        def("S.C::X", "S.B::X"),
                        def("S.D::X", "S.A::X"),
                        new Derivation(
                                "S.A::X",
                                List.of(LineageSource.constant("1", "value")),
                                Map.of(),
                                Map.of()),
                        new Derivation(
                                "S.B::X",
                                List.of(LineageSource.column("S.D::X", "filter")),
                                Map.of(),
                                Map.of()));
        return new LineageGraph(
                List.of(new LineageDocumentDO("1", "d", "d.sql", definitions, Map.of())),
                List.of(),
                relation -> !"filter".equals(relation.get("path")));
    }

    private static Derivation def(String target, String... sources) {
        return new Derivation(
                target,
                Arrays.stream(sources)
                        .map(source -> LineageSource.column(source, "value"))
                        .toList(),
                Map.of(),
                Map.of());
    }

    static final class Session implements LineageReadRepository.ReadSession {
        private final LineageGraph graph;
        private final Set<String> nodeIds = new HashSet<>();
        private int adjacencyCalls;
        private int maxBatch;

        Session(LineageGraph graph) {
            this.graph = graph;
        }

        @Override
        public DatabaseRevision revision() {
            return new DatabaseRevision("test", 1, 1, 1, "test");
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query) {
            throw new AssertionError("unused");
        }

        @Override
        public long relatedFieldCount(String id) {
            throw new AssertionError("unused");
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> projections(
                LineageProjectionQueryDO query) {
            throw new AssertionError("no payloads");
        }

        @Override
        public List<LineageProjectionRecordDO> nodes(List<String> ids) {
            maxBatch = Math.max(maxBatch, ids.size());
            nodeIds.addAll(ids);
            return ids.stream()
                    .filter(graph.nodeIds()::contains)
                    .map(id -> new LineageProjectionRecordDO(id, graph.node(id)))
                    .toList();
        }

        @Override
        public LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query) {
            adjacencyCalls++;
            maxBatch = Math.max(maxBatch, query.ids().size());
            var grouped = new TreeMap<String, LineageNeighborDO>();
            for (var relation : graph.relationRecordsForStorage()) {
                String source = (String) relation.get("source");
String target = (String) relation.get("target");

                if (query.level().equals("table")) {
                    source = (String) graph.node(source).get("parent_id");
                    target = (String) graph.node(target).get("parent_id");
                }
                if (source == null || target == null) {
                    continue;
                }
                if (query.valueOnly() && !graph.valueEdge(source, target)) {
                    continue;
                }
                if ((!query.includeSelf() && source.equals(target))
                        || (!query.includeConstants() && source.startsWith("constant:"))) {
                    continue;
                }
                if (!(query.direction().equals("upstream") && query.ids().contains(target))
                        && !(query.direction().equals("downstream")
                                && query.ids().contains(source))) {
                    continue;
                }
                String key = source + "\0" + target;
                grouped.put(
                        key,
                        new LineageNeighborDO(
                                source,
                                target,
                                grouped.containsKey(key)
                                        ? grouped.get(key).evidenceCount() + 1
                                        : 1));
            }
            return new LineageReadPageDO<>(
                    grouped.size(),
                    query.offset(),
                    grouped.values().stream().skip(query.offset()).limit(query.limit()).toList());
        }
    }
}
