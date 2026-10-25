package com.icbc.lineage.domain.graph;

import com.icbc.lineage.domain.catalog.NameDictionary;
import com.icbc.lineage.domain.catalog.TableNameMapper;
import com.icbc.lineage.domain.model.Derivation;
import com.icbc.lineage.domain.model.LineageDocument;
import com.icbc.lineage.domain.model.LineageSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

/** Graph contracts are independent of SQL parsing; the Druid suite checks the actual proof. */
public class testBusinessScope {
    private static final String ROOT = "column:S.ORG::X";
    private static final String MID = "column:S.ODS::X";
    private static final ValueLineageDecider SQL = new ValueLineageDecider() {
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
            return expression.matches("'[^']+'") ? expression.substring(1, expression.length() - 1) : "";
        }
        @Override
        public boolean provesBusinessPassthrough(Map<String, Object> logic, String source, String label) {
            return "T.X".equals(logic.get("expression"));
        }
    };

    @Test
    public void filtersRelationsByPathAndKeepsOriginalEvidence() {
        LineageGraph graph = graph(fixture());
        for (String tag : List.of("保函", "信用证", "其他")) {
            String expected = tag.equals("信用证") ? "column:S.B::X" : "column:S.A::X";
            Map<String, Object> data = query(graph, tag, "upstream", 2, "proven");
            assertEquals("applied", filter(data).get("status"));
            assertEquals(Set.of(ROOT, MID, expected), nodes(data));
            assertEquals(false, data.get("business_propagated"));
            assertEquals(true, data.get("candidate_business"));
            assertEquals(2, filter(data).get("max_proven_hops"));
            Map<String, Object> middle = edges(data).stream().filter(e -> MID.equals(e.get("target"))).findFirst().orElseThrow();
            assertEquals(1, middle.get("evidence_count"));
            assertEquals(1, middle.get("business_path_count"));
            assertEquals(0, middle.get("business_match_count"));
            Set<Integer> allowed = graph.business().evidenceIndexes(tag, ROOT, "proven");
            assertEquals(1, graph.evidence(MID, expected, MID, 0, 30, "", allowed).get("total"));
            assertTrue(((List<?>) graph.evidence(MID, expected, MID, 1, 1, "", allowed).get("items")).isEmpty());
        }
        Set<Integer> selected = graph.business().evidenceIndexes("保函", ROOT, "proven");
        assertEquals(0, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "p3", selected).get("total"));
        assertEquals(1, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "p1", selected).get("total"));
        assertEquals(2, graph.evidence(MID, "column:S.A::X", MID, 0, 20, "").get("total"));
        assertEquals(1L, graph.business().summary("保函", ROOT).get("candidate_branch_count"));
        assertEquals(0L, graph.business().summary("保函", MID).get("candidate_branch_count"));
        assertEquals(1, graph.business().evidenceIndexes("保函", ROOT, "legacy").size());
        assertFalse(graph.business().evidenceIndexes("保函", "", "proven").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> query(graph, "保函", "upstream", 2, "bad"));
        assertThrows(IllegalArgumentException.class, () -> graph.business().evidenceIndexes("保函", ROOT, "bad"));
    }

    @Test
    public void preservesDepthBudgetsConstantsMultipleInputsAndDownstream() {
        List<Derivation> definitions = fixture();
        Derivation middle = definitions.get(1);
        List<LineageSource> inputs = new ArrayList<>(middle.sources());
        inputs.add(LineageSource.column("S.A::Y", "p1"));
        inputs.add(LineageSource.constant("prefix", "p1"));
        definitions.set(1, new Derivation(middle.target(), inputs, middle.transformLogic(), Map.of()));
        LineageGraph graph = graph(definitions);
        for (int depth : List.of(0, 1, 2, 3, 100)) {
            Map<String, Object> data = query(graph, "保函", "upstream", depth, "proven");
            assertFalse(nodes(data).contains("column:S.B::X"));
            Map<String, Object> ordinary = graph.subgraph(ROOT, "both", depth, 120, false, 1000, null);
            Map<String, Object> both = query(graph, "保函", "both", depth, "proven");
            assertEquals(depth > 0, nodes(both).contains("column:S.DOWN::X"));
            Map<String, Object> downstream = query(graph, "保函", "downstream", depth, "proven");
            Map<String, Object> old = query(graph, "保函", "downstream", depth, "legacy");
            assertEquals(old.get("nodes"), downstream.get("nodes"));
            assertEquals(old.get("edges"), downstream.get("edges"));
            assertEquals("not_applicable", filter(downstream).get("status"));
            assertEquals(ordinary, graph.subgraph(ROOT, "both", depth, 120, false, 1000, null));
        }
        Map<String, Object> data = query(graph, "保函", "upstream", 3, "proven");
        assertEquals(Set.of(ROOT, MID, "column:S.A::X", "column:S.A::Y", "column:S.RAW::X"), nodes(data));
        assertEquals(2, edges(data).stream().mapToInt(e -> ((Number) e.get("business_path_count")).intValue()).sum());
        assertEquals(nodes(data).size() + 1, nodes(graph.business().fieldLineage(ROOT, "保函", "upstream", 3, 120, true, 1000)).size());
        assertTrue(((List<?>) graph.business().fieldLineage(ROOT, "保函", "upstream", 3, 2, false, 1000).get("reasons")).contains("node_limit"));
        assertTrue(((List<?>) graph.business().fieldLineage(ROOT, "保函", "upstream", 3, 120, false, 1).get("reasons")).contains("edge_limit"));
    }

    @Test
    public void uncertainDefinitionsFallBackToIdenticalLegacyGraph() {
        for (String reason : List.of("multiple_root", "multiple_middle", "multiple_label", "label_missing_path",
                "label_mismatch", "no_proof", "helper_middle", "helper_root", "cycle", "multiple_sources", "extra_path")) {
            List<Derivation> definitions = fixture();
            switch (reason) {
                case "multiple_root" -> definitions.add(definitions.get(0));
                case "multiple_middle" -> definitions.add(definitions.get(1));
                case "multiple_label" -> definitions.add(definitions.get(2));
                case "label_missing_path" -> changeLogic(definitions, 2, "p2", Map.of("expression", "T.MISSING"));
                case "label_mismatch" -> changeLogic(definitions, 2, "p2", Map.of("expression", "'其他'"));
                case "no_proof" -> changeLogic(definitions, 0, "p", Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X+1"));
                case "helper_middle" -> changeLogic(definitions, 1, "p1", Map.of("YWGSBM", "'保函'", "helper", true));
                case "helper_root" -> changeLogic(definitions, 0, "p", Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X", "helper", true));
                case "cycle" -> definitions.set(3, new Derivation("S.A::X", List.of(LineageSource.column("S.ORG::X", "p")), Map.of(), Map.of()));
                case "multiple_sources" -> definitions.set(0, new Derivation("S.ORG::X", List.of(LineageSource.column("S.ODS::X", "p"), LineageSource.column("S.ODS::Y", "p")), definitions.get(0).transformLogic(), Map.of()));
                case "extra_path" -> changeLogic(definitions, 1, "unused", Map.of("YWGSBM", "'额外业务'"));
            }
            LineageGraph graph = graph(definitions);
            Map<String, Object> data = query(graph, "保函", "upstream", 4, "proven");
            Map<String, Object> old = query(graph, "保函", "upstream", 4, "legacy");
            assertEquals(reason, "fallback", filter(data).get("status"));
            for (String key : List.of("nodes", "edges", "reasons", "boundary", "total_edges")) {
                assertEquals(reason + " " + key, old.get(key), data.get(key));
            }
            assertEquals(graph.business().relationIndexes("保函", ROOT), graph.business().evidenceIndexes("保函", ROOT, "proven"));
        }
    }

    @Test
    public void mappedProjectionUsesOriginalPathsAndRejectsMergedFields() {
        LineageGraph raw = graph(fixture());
        MappedLineageGraph mapped = new MappedLineageGraph(raw, TableNameMapper.empty(), NameDictionary.empty());
        Map<String, Object> data = mapped.decorateResult(query(mapped.projectedGraph(), "保函", "upstream", 3, "proven"));
        assertEquals("applied", filter(data).get("status"));
        assertTrue(((List<?>) data.get("nodes")).stream().map(n -> (Map<?, ?>) n)
                .anyMatch(n -> ROOT.equals(n.get("id")) && Boolean.TRUE.equals(n.get("business_match"))));
        assertTrue(edges(data).stream().allMatch(e -> ((Number) e.get("mapping_evidence_count")).intValue() == 0));
        TableNameMapper mapper = new TableNameMapper(Map.of("S.A", "S.B"), Map.of("S.A", List.of("fixture")), "", "", "memory", null);
        MappedLineageGraph merged = new MappedLineageGraph(raw, mapper, NameDictionary.empty());
        Map<String, Object> fallback = query(merged.projectedGraph(), "保函", "upstream", 3, "proven");
        assertEquals("fallback", filter(fallback).get("status"));
        assertEquals(query(merged.projectedGraph(), "保函", "upstream", 3, "legacy").get("edges"), fallback.get("edges"));
    }

    @Test
    public void noSqlAnalyzerNeverClaimsProof() {
        ValueLineageDecider declaredOnly = relation -> true;
        assertEquals("", declaredOnly.businessReference(Map.of(), "T.YWGSBM"));
        assertEquals("", declaredOnly.businessLiteral("'保函'"));
        assertFalse(declaredOnly.provesBusinessPassthrough(Map.of(), "S.ODS::X", "S.ODS::YWGSBM"));
        LineageGraph graph = new LineageGraph(List.of(document(fixture())), List.of());
        assertEquals("fallback", filter(query(graph, "保函", "upstream", 2, "proven", MID)).get("status"));
    }

    private List<Derivation> fixture() {
        return new ArrayList<>(List.of(
                new Derivation("S.ORG::X", List.of(LineageSource.column("S.ODS::X", "p")), Map.of("p", Map.of("YWGSBM", "T.YWGSBM", "expression", "T.X")), Map.of()),
                new Derivation("S.ODS::X", List.of(LineageSource.column("S.A::X", "p1"), LineageSource.column("S.B::X", "p2"), LineageSource.column("S.A::X", "p3")), Map.of("p1", Map.of("YWGSBM", "'保函'"), "p2", Map.of("YWGSBM", "'信用证'"), "p3", Map.of("YWGSBM", "'其他'")), Map.of()),
                new Derivation("S.ODS::YWGSBM", List.of(), Map.of("p1", Map.of("expression", "'保函'"), "p2", Map.of("expression", "'信用证'"), "p3", Map.of("expression", "'其他'")), Map.of()),
                new Derivation("S.A::X", List.of(LineageSource.column("S.RAW::X", "p")), Map.of(), Map.of()),
                new Derivation("S.DOWN::X", List.of(LineageSource.column("S.ORG::X", "p")), Map.of(), Map.of())));
    }

    private void changeLogic(List<Derivation> rows, int index, String path, Map<String, Object> value) {
        Derivation old = rows.get(index);
        Map<String, Map<String, Object>> logic = new LinkedHashMap<>(old.transformLogic());
        logic.put(path, value);
        rows.set(index, new Derivation(old.target(), old.sources(), logic, old.metadata()));
    }

    private LineageDocument document(List<Derivation> rows) {
        return new LineageDocument("1.0", "scope", "scope.sql", rows, Map.of("business_line", "east"));
    }

    private LineageGraph graph(List<Derivation> rows) {
        return new LineageGraph(List.of(document(rows)), List.of(), SQL);
    }

    private Map<String, Object> query(LineageGraph graph, String tag, String direction, int depth, String mode) {
        return query(graph, tag, direction, depth, mode, ROOT);
    }

    private Map<String, Object> query(LineageGraph graph, String tag, String direction, int depth, String mode, String root) {
        return graph.business().fieldLineage(root, tag, direction, depth, 120, false, 1000, mode);
    }

    private Map<?, ?> filter(Map<String, Object> data) {
        return (Map<?, ?>) data.get("business_filter");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> edges(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("edges");
    }

    private Set<String> nodes(Map<String, Object> data) {
        return ((List<?>) data.get("nodes")).stream().map(n -> String.valueOf(((Map<?, ?>) n).get("id"))).collect(Collectors.toSet());
    }
}
