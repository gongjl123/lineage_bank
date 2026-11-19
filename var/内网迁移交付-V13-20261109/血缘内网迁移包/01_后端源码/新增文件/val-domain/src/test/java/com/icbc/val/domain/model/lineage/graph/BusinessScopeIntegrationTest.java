package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Graph contracts are independent of SQL parsing; the Druid suite checks the actual proof. */
@org.junit.runner.RunWith(org.mockito.junit.MockitoJUnitRunner.class)
public class BusinessScopeIntegrationTest {
    @Test
    public void testStableQueryIdsKeepBusinessLinksWhenIndependentDocumentIsPrepended() {
        var original = document(fixture());
        // Same script name and contents, but an independently imported document identity.
        var independent =
                new LineageDocumentDO(
                        original.schemaVersion(),
                        "scope:independent:new",
                        original.scriptName(),
                        original.derivations(),
                        original.metadata());
        var before =
                new LineageGraph(List.of(original), List.of(), SQL)
                        .streamQueryRecords("raw", List.of())
                        .toList();
        var after =
                new LineageGraph(List.of(independent, original), List.of(), SQL)
                        .streamQueryRecords("raw", List.of())
                        .toList();
        var byId =
                after.stream()
                        .collect(
                                Collectors.toMap(
                                        com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO
                                                ::id,
                                        r -> r));
        Assert.assertEquals(after.size(), byId.size());
        for (var row : before) {
            // A second definition can invalidate a proven scope; those links must be removed
            // normally.
            if (row.kind()
                            == com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO.Kind
                                    .BUSINESS_LINK
                    && row.severity().equals("PROVEN")) {
                continue;
            }
            Assert.assertTrue("lost identity: " + row.kind(), byId.containsKey(row.id()));
            if (row.kind()
                    == com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO.Kind
                            .BUSINESS_LINK) {
                Assert.assertEquals(row.target(), byId.get(row.id()).target());
            }
        }
        Assert.assertTrue(
                after.stream()
                        .anyMatch(
                                r ->
                                        r.kind()
                                                == com.icbc.val.domain.model.lineage.query
                                                        .LineageRecordQueryDO.Kind.BUSINESS_LINK));
        after.stream()
                .filter(
                        r ->
                                r.kind()
                                        == com.icbc.val.domain.model.lineage.query
                                                .LineageRecordQueryDO.Kind.BUSINESS_LINK)
                .forEach(
                        r -> {
                            var evidence = byId.get(r.target());
                            Assert.assertNotNull(evidence);
                            Assert.assertEquals(
                                    com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO
                                            .Kind.EVIDENCE,
                                    evidence.kind());
                        });
    }

    @Test
    public void testPublishedBusinessHeadersRetainWholeGraphProofAtDepthZero() throws Exception {
        var graph = graph(fixture());
        var records = graph.streamQueryRecords("raw", graph.issues()).toList();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String tag : List.of("保函", "信用证", "其他")) {
            for (String root : List.of("", ROOT, MID, "table:S.ODS")) {
                var summary =
                        records.stream()
                                .filter(
                                        r ->
                                                r.kind()
                                                                == com.icbc.val.domain.model.lineage
                                                                        .query.LineageRecordQueryDO
                                                                        .Kind.BUSINESS_SUMMARY
                                                        && r.code().equals(tag)
                                                        && root.equals(r.target()))
                                .findFirst()
                                .orElseThrow();
                Assert.assertEquals(
                        json.readTree(json.writeValueAsBytes(graph.business().summary(tag, root))),
                        json.readTree(json.writeValueAsBytes(summary.detail())));
            }
            var plan =
                    records.stream()
                            .filter(
                                    r ->
                                            r.kind()
                                                            == com.icbc.val.domain.model.lineage
                                                                    .query.LineageRecordQueryDO.Kind
                                                                    .BUSINESS_PLAN
                                                    && r.code().equals(tag)
                                                    && ROOT.equals(r.target()))
                            .findFirst()
                            .orElseThrow()
                            .detail();
            var base = new LineageReadGraphTest.Session(graph);
            var session =
                    (com.icbc.val.domain.model.lineage.repository.LineageReadRepository.ReadSession)
                            java.lang.reflect.Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {
                                        com.icbc.val.domain.model.lineage.repository
                                                .LineageReadRepository.ReadSession.class
                                    },
                                    (p, m, a) -> {
                                        if (m.getName().equals("businessSummary")) {
                                            return graph.business().summary(tag, ROOT);
                                        }
                                        if (m.getName().equals("businessPlan")) {
                                            return plan;
                                        }
                                        try {
                                            return m.invoke(base, a);
                                        } catch (java.lang.reflect.InvocationTargetException e) {
                                            throw e.getCause();
                                        }
                                    });
            for (String mode : List.of("proven", "legacy")) {
                for (String direction : List.of("upstream", "downstream", "both")) {
                    var context =
                            new com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO(
                                    "raw",
                                    ROOT,
                                    tag,
                                    com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO
                                            .Purpose.FIELD,
                                    mode,
                                    direction);
                    var read =
                            new LineageReadBusinessGraph(session, context)
                                    .field(direction, 0, 1, false, 1);
                    var expected =
                            graph.business()
                                    .fieldLineage(
                                            ROOT,
                                            tag,
                                            direction,
                                            new LineageTraversalDO(0, 1, false, 1),
                                            mode);
                    Assert.assertEquals(
                            json.valueToTree(expected.get("business_filter")),
                            json.valueToTree(read.get("business_filter")));
                    Assert.assertEquals(
                            expected.get("candidate_business"), read.get("candidate_business"));
                    Assert.assertEquals(
                            expected.get("business_summary"), read.get("business_summary"));
                    Assert.assertEquals(
                            tag,
                            new LineageReadBusinessGraph(session, context)
                                    .annotate(read)
                                    .get("business_tag"));
                }
            }
        }
        var context =
                new com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO(
                        "raw",
                        ROOT,
                        "保函",
                        com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO.Purpose
                                .FIELD,
                        "proven");
        Assert.assertEquals(
                context,
                json.readValue(
                        json.writeValueAsBytes(context),
                        com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO.class));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO(
                                "raw",
                                ROOT,
                                " 保函 ",
                                com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO
                                        .Purpose.FIELD,
                                "proven"));
    }

    private static final String ROOT = "column:S.ORG::X";
    private static final String MID = "column:S.ODS::X";
    private static final ValueLineageDecider SQL =
            new ValueLineageDecider() {
                @Override
                public boolean suppliesTargetValue(Map<String, Object> relation) {
                    return !Boolean.TRUE.equals(((Map<?, ?>) relation.get("logic")).get("helper"));
                }

                @Override
                public String businessReference(Map<String, Object> logic, String expression) {
                    return expression.equals("T.YWGSBM") ? "S.ODS::YWGSBM" : "";
                }

                @Override
                public String businessLiteral(String expression) {
                    return expression.matches("'[^']+'")
                            ? expression.substring(1, expression.length() - 1)
                            : "";
                }

                @Override
                public boolean provesBusinessPassthrough(
                        Map<String, Object> logic, String source, String label) {
                    return "T.X".equals(logic.get("expression"));
                }
            };

    @Test
    public void testFiltersRelationsByPathAndKeepsOriginalEvidence() {
        LineageGraph graph = graph(fixture());
        for (String tag : List.of("保函", "信用证", "其他")) {
            String expected = tag.equals("信用证") ? "column:S.B::X" : "column:S.A::X";
            Map<String, Object> data = query(graph, tag, "upstream", 2, "proven");
            Assert.assertEquals("applied", filter(data).get("status"));
            Assert.assertEquals(Set.of(ROOT, MID, expected), nodes(data));
            Assert.assertEquals(false, data.get("business_propagated"));
            Assert.assertEquals(true, data.get("candidate_business"));
            Assert.assertEquals(2, filter(data).get("max_proven_hops"));
            Map<String, Object> middle =
                    edges(data).stream()
                            .filter(e -> MID.equals(e.get("target")))
                            .findFirst()
                            .orElseThrow();
            Assert.assertEquals(1, middle.get("evidence_count"));
            Assert.assertEquals(1, middle.get("business_path_count"));
            Assert.assertEquals(0, middle.get("business_match_count"));
            Set<Integer> allowed = graph.business().evidenceIndexes(tag, ROOT, "proven");
            Assert.assertEquals(
                    1, graph.evidence(MID, expected, MID, 0, 30, "", allowed).get("total"));
            Assert.assertTrue(
                    ((List<?>) graph.evidence(MID, expected, MID, 1, 1, "", allowed).get("items"))
                            .isEmpty());
        }
        Set<Integer> selected = graph.business().evidenceIndexes("保函", ROOT, "proven");
        Assert.assertEquals(
                0, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "p3", selected).get("total"));
        Assert.assertEquals(
                1, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "p1", selected).get("total"));
        Assert.assertEquals(2, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "").get("total"));
        Assert.assertEquals(1L, graph.business().summary("保函", ROOT).get("candidate_branch_count"));
        Assert.assertEquals(0L, graph.business().summary("保函", MID).get("candidate_branch_count"));
        Assert.assertEquals(1, graph.business().evidenceIndexes("保函", ROOT, "legacy").size());
        Assert.assertFalse(graph.business().evidenceIndexes("保函", "", "proven").isEmpty());
        Assert.assertThrows(
                IllegalArgumentException.class, () -> query(graph, "保函", "upstream", 2, "bad"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> graph.business().evidenceIndexes("保函", ROOT, "bad"));
    }

    @Test
    public void testPreservesDepthBudgetsConstantsMultipleInputsAndDownstream() {
        List<Derivation> definitions = fixture();
        Derivation middle = definitions.get(1);
        List<LineageSource> inputs = new ArrayList<>(middle.sources());
        inputs.add(LineageSource.column("S.A::Y", "p1"));
        inputs.add(LineageSource.constant("prefix", "p1"));
        definitions.set(
                1, new Derivation(middle.target(), inputs, middle.transformLogic(), Map.of()));
        LineageGraph graph = graph(definitions);
        for (int depth : List.of(0, 1, 2, 3, 100)) {
            Map<String, Object> data = query(graph, "保函", "upstream", depth, "proven");
            Assert.assertFalse(nodes(data).contains("column:S.B::X"));
            Map<String, Object> ordinary =
                    graph.subgraph(ROOT, "both", depth, 120, false, 1000, null);
            Map<String, Object> both = query(graph, "保函", "both", depth, "proven");
            Assert.assertEquals(depth > 0, nodes(both).contains("column:S.DOWN::X"));
            Map<String, Object> downstream = query(graph, "保函", "downstream", depth, "proven");
            Map<String, Object> old = query(graph, "保函", "downstream", depth, "legacy");
            Assert.assertEquals(old.get("nodes"), downstream.get("nodes"));
            Assert.assertEquals(old.get("edges"), downstream.get("edges"));
            Assert.assertEquals("not_applicable", filter(downstream).get("status"));
            Assert.assertEquals(
                    ordinary, graph.subgraph(ROOT, "both", depth, 120, false, 1000, null));
        }
        Map<String, Object> data = query(graph, "保函", "upstream", 3, "proven");
        Assert.assertEquals(
                Set.of(ROOT, MID, "column:S.A::X", "column:S.A::Y", "column:S.RAW::X"),
                nodes(data));
        Assert.assertEquals(
                2,
                edges(data).stream()
                        .mapToInt(e -> ((Number) e.get("business_path_count")).intValue())
                        .sum());
        Assert.assertEquals(
                nodes(data).size() + 1,
                nodes(graph.business().fieldLineage(ROOT, "保函", "upstream", 3, 120, true, 1000))
                        .size());
        Assert.assertTrue(
                ((List<?>)
                                graph.business()
                                        .fieldLineage(ROOT, "保函", "upstream", 3, 2, false, 1000)
                                        .get("reasons"))
                        .contains("node_limit"));
        Assert.assertTrue(
                ((List<?>)
                                graph.business()
                                        .fieldLineage(ROOT, "保函", "upstream", 3, 120, false, 1)
                                        .get("reasons"))
                        .contains("edge_limit"));
    }

    @Test
    public void testUncertainDefinitionsFallBackToIdenticalLegacyGraph() {
        for (String reason :
                List.of(
                        "multiple_root",
                        "multiple_middle",
                        "multiple_label",
                        "label_missing_path",
                        "label_mismatch",
                        "no_proof",
                        "helper_middle",
                        "helper_root",
                        "cycle",
                        "multiple_sources",
                        "extra_path")) {
            List<Derivation> definitions = fixture();
            switch (reason) {
                case "multiple_root" -> definitions.add(definitions.get(0));
                case "multiple_middle" -> definitions.add(definitions.get(1));
                case "multiple_label" -> definitions.add(definitions.get(2));
                case "label_missing_path" ->
                        changeLogic(definitions, 2, "p2", Map.of("expression", "T.MISSING"));
                case "label_mismatch" ->
                        changeLogic(definitions, 2, "p2", Map.of("expression", "'其他'"));
                case "no_proof" ->
                        changeLogic(
                                definitions,
                                0,
                                "p",
                                Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X+1"));
                case "helper_middle" ->
                        changeLogic(definitions, 1, "p1", Map.of("YWGSBM", "'保函'", "helper", true));
                case "helper_root" ->
                        changeLogic(
                                definitions,
                                0,
                                "p",
                                Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X", "helper", true));
                case "cycle" ->
                        definitions.set(
                                3,
                                new Derivation(
                                        "S.A::X",
                                        List.of(LineageSource.column("S.ORG::X", "p")),
                                        Map.of(),
                                        Map.of()));
                case "multiple_sources" ->
                        definitions.set(
                                0,
                                new Derivation(
                                        "S.ORG::X",
                                        List.of(
                                                LineageSource.column("S.ODS::X", "p"),
                                                LineageSource.column("S.ODS::Y", "p")),
                                        definitions.get(0).transformLogic(),
                                        Map.of()));
                case "extra_path" ->
                        changeLogic(definitions, 1, "unused", Map.of("YWGSBM", "'额外业务'"));
            }
            LineageGraph graph = graph(definitions);
            Map<String, Object> data = query(graph, "保函", "upstream", 4, "proven");
            Map<String, Object> old = query(graph, "保函", "upstream", 4, "legacy");
            Assert.assertEquals(reason, "fallback", filter(data).get("status"));
            for (String key : List.of("nodes", "edges", "reasons", "boundary", "total_edges")) {
                Assert.assertEquals(reason + " " + key, old.get(key), data.get(key));
            }
            Assert.assertEquals(
                    graph.business().relationIndexes("保函", ROOT),
                    graph.business().evidenceIndexes("保函", ROOT, "proven"));
        }
    }

    @Test
    public void testMappedProjectionUsesOriginalPathsAndRejectsMergedFields() {
        LineageGraph raw = graph(fixture());
        MappedLineageGraph mapped =
                new MappedLineageGraph(raw, TableNameMapper.empty(), NameDictionary.empty());
        Map<String, Object> data =
                mapped.decorateResult(
                        query(mapped.projectedGraph(), "保函", "upstream", 3, "proven"));
        Assert.assertEquals("applied", filter(data).get("status"));
        Assert.assertTrue(
                ((List<?>) data.get("nodes"))
                        .stream()
                                .map(n -> (Map<?, ?>) n)
                                .anyMatch(
                                        n ->
                                                ROOT.equals(n.get("id"))
                                                        && Boolean.TRUE.equals(
                                                                n.get("business_match"))));
        Assert.assertTrue(
                edges(data).stream()
                        .allMatch(e -> ((Number) e.get("mapping_evidence_count")).intValue() == 0));
        TableNameMapper mapper =
                new TableNameMapper(
                        Map.of("S.A", "S.B"),
                        Map.of("S.A", List.of("fixture")),
                        "",
                        "",
                        "memory",
                        null);
        MappedLineageGraph merged = new MappedLineageGraph(raw, mapper, NameDictionary.empty());
        Map<String, Object> fallback =
                query(merged.projectedGraph(), "保函", "upstream", 3, "proven");
        Assert.assertEquals("fallback", filter(fallback).get("status"));
        Assert.assertEquals(
                query(merged.projectedGraph(), "保函", "upstream", 3, "legacy").get("edges"),
                fallback.get("edges"));
    }

    @Test
    public void testNoSqlAnalyzerNeverClaimsProof() {
        ValueLineageDecider declaredOnly = relation -> true;
        Assert.assertEquals("", declaredOnly.businessReference(Map.of(), "T.YWGSBM"));
        Assert.assertEquals("", declaredOnly.businessLiteral("'保函'"));
        Assert.assertFalse(
                declaredOnly.provesBusinessPassthrough(Map.of(), "S.ODS::X", "S.ODS::YWGSBM"));
        LineageGraph graph = new LineageGraph(List.of(document(fixture())), List.of());
        Assert.assertEquals(
                "fallback", filter(query(graph, "保函", "upstream", 2, "proven", MID)).get("status"));
    }

    private List<Derivation> fixture() {
        return new ArrayList<>(
                List.of(
                        new Derivation(
                                "S.ORG::X",
                                List.of(LineageSource.column("S.ODS::X", "p")),
                                Map.of("p", Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X")),
                                Map.of()),
                        new Derivation(
                                "S.ODS::X",
                                List.of(
                                        LineageSource.column("S.A::X", "p1"),
                                        LineageSource.column("S.B::X", "p2"),
                                        LineageSource.column("S.A::X", "p3")),
                                Map.of(
                                        "p1",
                                        Map.of("YWGSBM", "'保函'"),
                                        "p2",
                                        Map.of("YWGSBM", "'信用证'"),
                                        "p3",
                                        Map.of("YWGSBM", "'其他'")),
                                Map.of()),
                        new Derivation(
                                "S.ODS::YWGSBM",
                                List.of(),
                                Map.of(
                                        "p1",
                                        Map.of("expression", "'保函'"),
                                        "p2",
                                        Map.of("expression", "'信用证'"),
                                        "p3",
                                        Map.of("expression", "'其他'")),
                                Map.of()),
                        new Derivation(
                                "S.A::X",
                                List.of(LineageSource.column("S.RAW::X", "p")),
                                Map.of(),
                                Map.of()),
                        new Derivation(
                                "S.DOWN::X",
                                List.of(LineageSource.column("S.ORG::X", "p")),
                                Map.of(),
                                Map.of())));
    }

    private void changeLogic(
            List<Derivation> rows, int index, String path, Map<String, Object> value) {
        Derivation old = rows.get(index);
        Map<String, Map<String, Object>> logic = new LinkedHashMap<>(old.transformLogic());
        logic.put(path, value);
        rows.set(index, new Derivation(old.target(), old.sources(), logic, old.metadata()));
    }

    private LineageDocumentDO document(List<Derivation> rows) {
        return new LineageDocumentDO(
                "1.0", "scope", "scope.sql", rows, Map.of("business_line", "east"));
    }

    private LineageGraph graph(List<Derivation> rows) {
        return new LineageGraph(List.of(document(rows)), List.of(), SQL);
    }

    private Map<String, Object> query(
            LineageGraph graph, String tag, String direction, int depth, String mode) {
        return query(graph, tag, direction, depth, mode, ROOT);
    }

    private Map<String, Object> query(
            LineageGraph graph, String tag, String direction, int depth, String mode, String root) {
        return graph.business()
                .fieldLineage(
                        root,
                        tag,
                        direction,
                        new LineageTraversalDO(depth, 120, false, 1000),
                        mode);
    }

    private Map<?, ?> filter(Map<String, Object> data) {
        return (Map<?, ?>) data.get("business_filter");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> edges(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("edges");
    }

    private Set<String> nodes(Map<String, Object> data) {
        return ((List<?>) data.get("nodes"))
                .stream()
                        .map(n -> String.valueOf(((Map<?, ?>) n).get("id")))
                        .collect(Collectors.toSet());
    }
}
