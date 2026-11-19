package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class MappedLineageGraphTest {
    @Test
    public void testPublicationLinesAggregateMultipleApplicationsAndBusinessLines() {
        var raw =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1.0",
                                        "east-doc",
                                        "a.sql",
                                        List.of(derivation("S.T::ID", List.of())),
                                        Map.of(
                                                "business_line",
                                                "east",
                                                "application",
                                                "APP",
                                                "import_schema",
                                                "S")),
                                new LineageDocumentDO(
                                        "1.0",
                                        "ybt-doc",
                                        "b.sql",
                                        List.of(derivation("Q.U::ID", List.of())),
                                        Map.of(
                                                "business_line",
                                                "ybt",
                                                "application",
                                                "OTHER",
                                                "import_schema",
                                                "Q")),
                                new LineageDocumentDO(
                                        "1.0",
                                        "east-next",
                                        "c.sql",
                                        List.of(derivation("S.V::ID", List.of())),
                                        Map.of(
                                                "business_line",
                                                "east",
                                                "application",
                                                "APP_LAST",
                                                "import_schema",
                                                "S"))),
                        List.of());
        var mapped = new MappedLineageGraph(raw, TableNameMapper.empty(), NameDictionary.empty());
        var lines =
                mapped.streamQueryRecords()
                        .filter(
                                row ->
                                        row.view().equals("raw")
                                                && row.kind()
                                                        == com.icbc.val.domain.model.lineage.query
                                                                .LineageRecordQueryDO.Kind.LINES)
                        .findFirst()
                        .orElseThrow()
                        .detail();
        var rows = (List<Map<String, Object>>) lines.get("items");
        var east =
                rows.stream().filter(row -> row.get("id").equals("east")).findFirst().orElseThrow();
        Assert.assertEquals("APP_LAST / S", east.get("name"));
        Assert.assertEquals(2L, east.get("documents"));
        Assert.assertEquals(2L, east.get("tables"));
        Assert.assertEquals(2L, east.get("columns"));
    }

    @Test
    public void testStreamsPublicationRowsWithoutChangingQuerySemantics() {
        var mapped = graph();
        var nodes = mapped.streamQueryNodes().toList();
        Assert.assertEquals(mapped.projectedGraph().entityRecords().size(), nodes.size());
        for (var row : nodes) {
            Assert.assertEquals(mapped.node(String.valueOf(row.get("id"))), row.get("detail"));
            Assert.assertTrue(row.get("search_terms") instanceof List<?>);
            Assert.assertNotNull(row.get("sort_key"));
        }
        mapped.streamQueryAliases()
                .forEach(
                        entry ->
                                Assert.assertEquals(
                                        mapped.resolve(entry.getKey()), entry.getValue()));
        var edges = mapped.streamQueryEdges().toList();
        Assert.assertFalse(edges.isEmpty());
        for (var row : edges) {
            Assert.assertEquals(
                    mapped.projectedGraph()
                            .edgeRelationIndexes(
                                    String.valueOf(row.get("level")),
                                    String.valueOf(row.get("source")),
                                    String.valueOf(row.get("target")))
                            .size(),
                    row.get("evidence_count"));
            Assert.assertNotNull(row.get("mapping_evidence_count"));
            Assert.assertNotNull(row.get("business_lines"));
        }
        Assert.assertFalse(
                new com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException()
                        .getMessage()
                        .isBlank());
        var records = mapped.streamQueryRecords().toList();
        Assert.assertEquals(
                records.size(),
                records.stream()
                        .map(com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO::id)
                        .distinct()
                        .count());
        Assert.assertEquals(
                mapped.stats(),
                records.stream()
                        .filter(
                                row ->
                                        row.view().equals("mapped")
                                                && row.kind()
                                                        == com.icbc.val.domain.model.lineage.query
                                                                .LineageRecordQueryDO.Kind.STATS)
                        .findFirst()
                        .orElseThrow()
                        .detail());
        Assert.assertEquals(
                ((Number) mapped.mappingSummary().get("pending_fields")).longValue(),
                records.stream()
                        .filter(
                                row ->
                                        row.kind()
                                                == com.icbc.val.domain.model.lineage.query
                                                        .LineageRecordQueryDO.Kind.MAPPING_STATUS)
                        .count());
    }

    @Test
    public void testSearchNamesRemainSpecificToEachDictionarySnapshot() {
        LineageGraph raw =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1.0",
                                        "names",
                                        "names.sql",
                                        List.of(
                                                derivation(
                                                        "S.BD_ODS_ACCOUNT::ID",
                                                        List.of(
                                                                LineageSource.column(
                                                                        "S.SOURCE::ID", "p")))),
                                        Map.of())),
                        List.of());
        NameDictionary oldNames =
                new NameDictionary(
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "ACCOUNT",
                                        "table_name_cn",
                                        "旧账户",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "Straße旧编号")),
                        List.of(),
                        "database",
                        null);
        NameDictionary newNames =
                new NameDictionary(
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "ACCOUNT",
                                        "table_name_cn",
                                        "新账户",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "新编号")),
                        List.of(),
                        "database",
                        null);
        MappedLineageGraph previous =
                new MappedLineageGraph(raw, TableNameMapper.empty(), oldNames);
        MappedLineageGraph refreshed = previous.withDictionary(newNames);
        Assert.assertSame(previous.projectedGraph(), refreshed.projectedGraph());
        Assert.assertEquals(
                1,
                previous.search(
                                new LineageNodeFilterDO(" strasse ", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                1,
                previous.search(
                                new LineageNodeFilterDO("旧账户", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                0,
                refreshed
                        .search(
                                new LineageNodeFilterDO("旧账户", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                1,
                refreshed
                        .search(
                                new LineageNodeFilterDO("新编号", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                0,
                previous.search(
                                new LineageNodeFilterDO("新编号", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                0,
                refreshed
                        .withDictionary(NameDictionary.empty())
                        .search(
                                new LineageNodeFilterDO("新编号", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
    }

    @Test
    public void testSearchDoesNotMatchAcrossSeparateMetadataFields() {
        MappedLineageGraph graph = graph();
        Assert.assertEquals(
                0,
                graph.search(
                                new LineageNodeFilterDO("F\u0000BUS.B", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                1,
                graph.search(
                                new LineageNodeFilterDO("src.c::f", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                0,
                graph.search(
                                new LineageNodeFilterDO("not-found", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
    }

    @Test
    public void testRuntimeColumnProjectionKeepsKnownPendingFieldsAndUnknownFieldFallback() {
        MappedLineageGraph view = graph();
        LineageGraph projected = view.projectedGraph();
        Assert.assertEquals("column:BUS.B::F", projected.projectNodeId("column:SRC.C::F"));
        Assert.assertEquals(
                "column:SRC.A::MISSING", projected.projectNodeId("column:src.a::missing"));
        Assert.assertEquals("column:BUS.B::NEW", projected.projectNodeId("column:src.a::new"));
        Assert.assertEquals("column:UNKNOWN::ID", projected.projectNodeId("column:unknown::id"));
        Assert.assertEquals("table:SRC.A", projected.projectNodeId("table:SRC.A"));
    }

    @Test
    public void testPaginatesMappedResultsAndRetainsAliasAndStatusFilters() {
        MappedLineageGraph graph = graph();
        for (String query : List.of("", "SRC.C", "BUS.B", "MISSING", "REPORT")) {
            Map<String, Object> all =
                    graph.search(
                            new LineageNodeFilterDO(query, "column", "", "all", ""),
                            0,
                            100,
                            "east",
                            null);
            List<?> rows = (List<?>) all.get("items");
            for (int offset = 0; offset <= rows.size() + 1; offset++) {
                Map<String, Object> page =
                        graph.search(
                                new LineageNodeFilterDO(query, "column", "", "all", ""),
                                offset,
                                1,
                                "east",
                                null);
                Assert.assertEquals(all.get("total"), page.get("total"));
                Assert.assertEquals(
                        rows.stream().skip(offset).limit(1).toList(), page.get("items"));
            }
        }
        Assert.assertEquals(
                0,
                graph.search(
                                new LineageNodeFilterDO("", "column", "", "defined", ""),
                                0,
                                10,
                                "ybt",
                                null)
                        .get("total"));
        Assert.assertEquals(
                0,
                graph.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                Set.of())
                        .get("total"));
        Assert.assertEquals(
                List.of(),
                graph.search(
                                new LineageNodeFilterDO("BUS.B", "column", "", "all", ""),
                                0,
                                0,
                                "",
                                null)
                        .get("items"));
    }

    @Test
    public void testRefreshesChineseNamesWithoutRebuildingTheProjection() {
        LineageGraph raw =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1.0",
                                        "names",
                                        "names.sql",
                                        List.of(
                                                new Derivation(
                                                        "S.BD_ODS_ACCOUNT::ID",
                                                        List.of(
                                                                LineageSource.column(
                                                                        "S.SOURCE::ID", "p")),
                                                        Map.of("p", Map.of("expression", "A.ID")),
                                                        Map.of())),
                                        Map.of())),
                        List.of());
        MappedLineageGraph previous =
                new MappedLineageGraph(raw, TableNameMapper.empty(), NameDictionary.empty());
        NameDictionary dictionary =
                new NameDictionary(
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "ACCOUNT",
                                        "table_name_cn",
                                        "账户",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "账户编号")),
                        List.of(),
                        "database",
                        null);
        MappedLineageGraph refreshed = previous.withDictionary(dictionary);
        Assert.assertSame(previous.projectedGraph(), refreshed.projectedGraph());
        Assert.assertEquals("", previous.node("column:S.BD_ODS_ACCOUNT::ID").get("chinese_name"));
        Assert.assertEquals(
                "账户编号", refreshed.node("column:S.BD_ODS_ACCOUNT::ID").get("chinese_name"));
        Assert.assertEquals(
                1,
                refreshed
                        .search(
                                new LineageNodeFilterDO("账户编号", "column", "", "all", ""),
                                0,
                                20,
                                "",
                                null)
                        .get("total"));
    }

    @Test
    public void testGroupsMappedTablesAndKeepsMissingFieldsPending() {
        MappedLineageGraph graph = graph();

        Assert.assertEquals("table:BUS.B", graph.resolve("table:SRC.A"));
        Assert.assertEquals("column:BUS.B::F", graph.resolve("column:SRC.C::F"));
        Map<String, Object> table = graph.node("table:SRC.A");
        Assert.assertEquals(List.of("BUS.B", "SRC.A", "SRC.C"), table.get("original_names"));
        Assert.assertEquals(3, table.get("mapping_member_count"));
        Assert.assertEquals(2L, table.get("pending_field_count"));
        Map<String, Object> field = graph.node("column:SRC.A::F");
        Assert.assertEquals("BUS.B::F", field.get("display_qualified_name"));

        Map<String, Object> pending = graph.node("column:SRC.A::MISSING");
        Assert.assertEquals("table:BUS.B", pending.get("parent_id"));
        Assert.assertEquals(true, pending.get("mapping_pending"));
        Assert.assertEquals("field_missing", pending.get("mapping_status"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> graph.resolve("column:BUS.B::MISSING"));

        Map<String, Object> status = graph.mappingStatus("missing", 0, 20, null);
        Assert.assertEquals(1, status.get("total"));
        Assert.assertEquals(
                0,
                graph.mappingStatus("missing", 1, 20, Set.of("column:SRC.A::MISSING")).get("items")
                                instanceof List<?> rows
                        ? rows.size()
                        : -1);
        Assert.assertEquals(2, graph.mappingSummary().get("pending_fields"));
        Assert.assertEquals(2, graph.mappingStatus("", 0, 20, null).get("total"));
        Assert.assertFalse(graph.issues().isEmpty());
        Assert.assertTrue(graph.business() != null && graph.projectedGraph() != null);
    }

    @Test
    public void testSearchesAliasesAndUsesOneMappedProjectionForAllQueries() {
        MappedLineageGraph graph = graph();

        Assert.assertEquals(
                1,
                graph.search(
                                new LineageNodeFilterDO("SRC.C", "table", "", "all", ""),
                                0,
                                20,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                3,
                graph.search(
                                new LineageNodeFilterDO(
                                        "BUS.B", "column", "", "all", "table:SRC.A"),
                                0,
                                20,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                1,
                graph.search(
                                new LineageNodeFilterDO(
                                        "BUS.B", "column", "", "all", "table:SRC.A"),
                                0,
                                20,
                                "",
                                Set.of("column:SRC.A::F"))
                        .get("total"));
        Map<String, Object> stats = graph.stats();
        Assert.assertEquals("mapped", stats.get("lineage_view"));
        Assert.assertTrue(
                ((Number) ((Map<?, ?>) stats.get("original_counts")).get("tables")).intValue()
                        > ((Number) stats.get("tables")).intValue());

        Map<String, Object> subgraph =
                graph.subgraph("column:SRC.A::F", "both", 2, 30, true, 30, null);
        Assert.assertEquals(
                "mapped",
                graph.decorateResult(
                                graph.projectedGraph()
                                        .subgraph("column:BUS.B::F", "both", 1, 30, true, 30, null))
                        .get("lineage_view"));
        Assert.assertEquals("column:BUS.B::F", subgraph.get("root"));
        Assert.assertEquals("mapped", subgraph.get("lineage_view"));
        Assert.assertTrue(
                ((List<?>) subgraph.get("edges"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(
                                        item ->
                                                ((Number) item.get("mapping_evidence_count"))
                                                                .intValue()
                                                        > 0));
        Assert.assertTrue(
                ((Number) graph.impact("column:SRC.A::F", 5, 50).get("total")).intValue() > 0);
        Assert.assertTrue(
                ((Number) graph.associatedTables("table:SRC.A", 50).get("total")).intValue() > 0);
        Assert.assertEquals(
                List.of("table:LAKE.RAW", "table:BUS.B", "table:REPORT.OUT"),
                graph.tablePath("table:LAKE.RAW", "table:REPORT.OUT", "downstream", 50)
                        .get("path"));
    }

    @Test
    public void testRetainsOriginalEvidenceDefinitionsAndMappingBasis() {
        MappedLineageGraph graph = graph();

        Map<String, Object> evidence =
                graph.evidence(
                        "column:REPORT.OUT::F",
                        "column:SRC.A::F",
                        "column:REPORT.OUT::F",
                        0,
                        20,
                        "");
        Assert.assertEquals(
                0,
                graph.evidence("column:REPORT.OUT::F", "", "", 0, 20, "", Set.of()).get("total"));
        Assert.assertEquals(2, evidence.get("total"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) evidence.get("items");
        Assert.assertEquals(
                Set.of("column:SRC.A::F", "column:SRC.C::F"),
                items.stream()
                        .map(item -> String.valueOf(item.get("original_source")))
                        .collect(java.util.stream.Collectors.toSet()));
        Assert.assertTrue(
                items.stream()
                        .allMatch(item -> !((Map<?, ?>) item.get("mapping_basis")).isEmpty()));

        Map<String, Object> definitions = graph.definitions("column:SRC.A::F", 0, 20, "");
        Assert.assertEquals(2, definitions.get("total"));
        Assert.assertTrue(
                ((List<?>) definitions.get("items"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(
                                        item ->
                                                "column:SRC.A::F"
                                                        .equals(item.get("original_target"))));
        Assert.assertEquals(
                0, graph.evidence("column:REPORT.OUT::F", "", "", 0, 20, "not-found").get("total"));
    }

    private MappedLineageGraph graph() {
        LineageDocumentDO document =
                new LineageDocumentDO(
                        "1.0",
                        "mapping",
                        "mapping.sql",
                        List.of(
                                derivation(
                                        "BUS.B::F",
                                        List.of(LineageSource.column("LAKE.RAW::F", "raw"))),
                                derivation(
                                        "SRC.A::F",
                                        List.of(LineageSource.column("SRC.UP::F", "up"))),
                                derivation(
                                        "REPORT.OUT::F",
                                        List.of(
                                                LineageSource.column("SRC.A::F", "a"),
                                                LineageSource.column("SRC.C::F", "c"),
                                                LineageSource.constant("1", "constant"))),
                                derivation(
                                        "REPORT.OUT::MISSING",
                                        List.of(LineageSource.column("SRC.A::MISSING", "missing"))),
                                derivation(
                                        "REPORT.OUT::OTHER",
                                        List.of(LineageSource.column("SRC.C::OTHER", "other")))),
                        Map.of("business_line", "east"));
        LineageGraph raw = new LineageGraph(List.of(document), List.of());
        TableNameMapper mapper =
                new TableNameMapper(
                        Map.of("SRC.A", "BUS.B", "SRC.C", "BUS.B"),
                        Map.of("SRC.A", List.of("EAST湖表映射"), "SRC.C", List.of("EAST湖表映射")),
                        "mapping.xlsx",
                        "fixture",
                        "database",
                        "2026-10-22T00:00:00Z");
        return new MappedLineageGraph(raw, mapper, NameDictionary.empty());
    }

    private Derivation derivation(String target, List<LineageSource> sources) {
        return new Derivation(target, sources, Map.of(), Map.of());
    }
}
