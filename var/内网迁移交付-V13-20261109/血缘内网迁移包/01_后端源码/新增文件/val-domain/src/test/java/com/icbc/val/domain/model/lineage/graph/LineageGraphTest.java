package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class LineageGraphTest {

    @Test
    public void testAssetLookupUsesIndependentExactConditionsAndDirectNeighbors() {
        String table = "table:" + ScopedReference.encode("APP", "S.T");
        String input = "table:" + ScopedReference.encode("APP", "X.INPUT");
        var graph =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1",
                                        "asset",
                                        "asset.sql",
                                        List.of(
                                                new Derivation(
                                                        ScopedReference.encode("APP", "S.T::ID"),
                                                        List.of(
                                                                LineageSource.column(
                                                                        ScopedReference.encode(
                                                                                "APP",
                                                                                "X.INPUT::ID"),
                                                                        "p")),
                                                        Map.of(),
                                                        Map.of()),
                                                new Derivation(
                                                        ScopedReference.encode("APP", "Q.T::ID"),
                                                        List.of(),
                                                        Map.of(),
                                                        Map.of()),
                                                new Derivation(
                                                        ScopedReference.encode("OTHER", "S.T::ID"),
                                                        List.of(),
                                                        Map.of(),
                                                        Map.of())),
                                        Map.of())),
                        List.of());
        Assert.assertEquals(3, graph.findTableIds(" t ", null, null).size());
        Assert.assertEquals(2, graph.findTableIds("T", "app", "").size());
        Assert.assertEquals(2, graph.findTableIds("T", "", "s").size());
        Assert.assertEquals(List.of(table), graph.findTableIds("T", "APP", "S"));
        Assert.assertTrue(graph.findTableIds("T", "APP", "ABSENT").isEmpty());
        Assert.assertTrue(graph.findTableIds("T_NOT", "", "").isEmpty());
        Assert.assertEquals(1, graph.fieldIds(table).size());
        Assert.assertEquals(List.of(input), graph.directNodeIds(table, "upstream"));
        Assert.assertTrue(graph.directNodeIds(table, "downstream").isEmpty());
        Assert.assertEquals(List.of(table), graph.directNodeIds(input, "downstream"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> graph.fieldIds(graph.fieldIds(table).get(0)));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> graph.directNodeIds(table, "both"));
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> graph.fieldIds(table).clear());
    }

    @Test
    public void testStableIdsKeepLegacyJsonEscapingSeparatorsAndNullConstants() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String dataset = "中\"文\\path\n" + (char) 0;
        List<String> values =
                java.util.Arrays.asList(
                        "normal", "\"\\\b\f\n\r\t", "中文😀", "x" + (char) 0 + (char) 1, null);
        List<LineageSource> sources = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            sources.add(LineageSource.constant(values.get(i), "p" + i));
        }
        LineageGraph graph =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1",
                                        dataset,
                                        "a.sql",
                                        List.of(
                                                new Derivation(
                                                        "S.T::X", sources, Map.of(), Map.of())),
                                        Map.of())),
                        List.of());
        java.util.function.Function<Object[], String> previous =
                parts -> {
                    try {
                        List<String> encoded = new ArrayList<>();
                        for (Object part : parts) {
                            encoded.add(json.writeValueAsString(part));
                        }
                        return com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(
                                "[" + String.join(", ", encoded) + "]");
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                };
        Assert.assertEquals(
                previous.apply(new Object[] {dataset, 0}),
                graph.derivationRecords().get(0).get("id"));
        List<Map<String, Object>> relations = graph.relationRecordsForStorage();
        for (int i = 0; i < values.size(); i++) {
            Assert.assertEquals(
                    previous.apply(new Object[] {dataset, 0, i}), relations.get(i).get("id"));
            Assert.assertEquals(
                    "constant:" + previous.apply(new Object[] {values.get(i)}),
                    relations.get(i).get("source"));
        }
    }

    private static final String TABLE_A = "table:BANK.A";
    private static final String TABLE_B = "table:BANK.B";
    private static final String TABLE_C = "table:BANK.C";
    private static final String COLUMN_A_ID = "column:BANK.A::ID";
    private static final String COLUMN_B_ID = "column:BANK.B::ID";
    private static final String COLUMN_C_ID = "column:BANK.C::ID";

    @Test
    public void testStreamsStorageRowsWithoutChangingContentOrParentOrder() {
        LineageGraph graph = new LineageGraph(documents(), List.of());
        List<Map<String, Object>> entities = graph.streamEntityRecordsForStorage().toList();
        Assert.assertEquals(Set.copyOf(graph.entityRecords()), Set.copyOf(entities));
        Set<String> parents = new java.util.HashSet<>();
        for (Map<String, Object> entity : entities) {
            if (entity.get("parent_id") != null) {
                Assert.assertTrue(parents.contains(entity.get("parent_id")));
            }
            parents.add(String.valueOf(entity.get("id")));
        }
        List<Map<String, Object>> definitions = graph.streamDerivationRecordsForStorage().toList();
        List<Map<String, Object>> relations = graph.streamRelationRecordsForStorage().toList();
        Assert.assertEquals(graph.derivationRecords(), definitions);
        Assert.assertEquals(graph.relationRecordsForStorage(), relations);
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> definitions.get(0).put("target", "changed"));
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> relations.get(0).put("source", "changed"));
    }

    @Test
    public void testBuildsSnapshotAndExposesCatalogStatistics() {
        LineageIssue retained =
                LineageIssue.of("BASE", "base", "doc", "", LineageIssue.Severity.INFO);
        LineageIssue stale =
                LineageIssue.of("EMPTY_SOURCES", "stale", "doc", "", LineageIssue.Severity.INFO);
        LineageGraph graph = new LineageGraph(documents(), List.of(retained, stale));

        Assert.assertEquals(COLUMN_A_ID, graph.resolve(COLUMN_A_ID));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> graph.resolve("column:MISSING::ID"));
        Map<String, Object> stats = graph.stats();
        Assert.assertEquals(6, stats.get("documents"));
        Assert.assertEquals(10L, stats.get("columns"));
        Assert.assertEquals(1L, stats.get("constants"));
        Assert.assertEquals(1L, stats.get("external_columns"));
        Assert.assertTrue(((Number) stats.get("relations")).intValue() >= 9);
        Assert.assertTrue(((List<?>) stats.get("namespaces")).contains("BANK"));
        Assert.assertTrue(((Map<?, ?>) stats.get("issue_counts")).containsKey("EXTERNAL_SOURCE"));
        Assert.assertTrue(
                ((Map<?, ?>) stats.get("issue_counts")).containsKey("EMPTY_SOURCES_USED"));
        Map<String, Object> expectedStats = graph.stats();
        ((Map<?, ?>) stats.get("issue_counts")).clear();
        ((Map<?, ?>) stats.get("cycles")).clear();
        Map<?, ?> analysis = (Map<?, ?>) stats.get("sql_analysis");
        ((Map<?, ?>) analysis.get("statuses")).clear();
        analysis.clear();
        stats.clear();
        Assert.assertEquals(expectedStats, graph.stats());
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> ((List<?>) expectedStats.get("namespaces")).clear());
        Assert.assertTrue(graph.issues().stream().anyMatch(item -> item.code().equals("BASE")));
        Assert.assertFalse(
                graph.issues().stream().anyMatch(item -> item.message().equals("stale")));
        Assert.assertFalse(graph.entityRecords().isEmpty());
        Assert.assertFalse(graph.derivationRecords().isEmpty());
        Assert.assertFalse(graph.relationRecordsForStorage().isEmpty());
        Assert.assertTrue(
                graph.relationRecordsForStorage().stream()
                        .allMatch(item -> item.containsKey("derivation_id")));

        Map<String, Object> node = graph.node(COLUMN_A_ID);
        Assert.assertEquals("column", node.get("type"));
        Assert.assertEquals(TABLE_A, node.get("parent_id"));
        Assert.assertEquals(List.of("east"), node.get("defined_lines"));
        Assert.assertTrue(((Number) node.get("downstream_count")).intValue() > 0);
        Assert.assertEquals(4, graph.node(TABLE_A).get("field_count"));
        Assert.assertEquals(1, graph.node("column:BANK.A::SELF").get("self_reference_count"));
        Assert.assertTrue((Boolean) graph.node("column:BANK.X::ID").get("multi_node_cycle"));
        Assert.assertFalse(graph.cycleComponents("column").isEmpty());
        Assert.assertTrue(graph.cycleComponents("missing").isEmpty());
    }

    @Test
    public void testSearchesAndTraversesAtColumnAndTableLevel() {
        LineageGraph graph = new LineageGraph(documents(), List.of());

        Map<String, Object> search =
                graph.search(
                        new LineageNodeFilterDO("ID", "column", "BANK", "defined", ""),
                        0,
                        20,
                        BusinessLine.EAST.name().toLowerCase(),
                        null);
        Assert.assertTrue(((Number) search.get("total")).intValue() >= 5);
        Map<String, Object> children =
                graph.search(
                        new LineageNodeFilterDO("", "all", "", "all", TABLE_A),
                        0,
                        10,
                        "",
                        Set.of(COLUMN_A_ID));
        Assert.assertEquals(1, children.get("total"));

        Map<String, Object> columns = graph.subgraph(COLUMN_B_ID, "both", 1, 20, false, 20, null);
        Assert.assertEquals("column", columns.get("level"));
        Assert.assertEquals(3, ((List<?>) columns.get("nodes")).size());
        Assert.assertTrue((Boolean) columns.get("truncated"));
        Assert.assertTrue(((List<?>) columns.get("reasons")).contains("depth_limit"));

        Map<String, Object> constants =
                graph.subgraph(COLUMN_A_ID, "upstream", 1, 20, true, 20, null);
        Assert.assertTrue(
                ((List<?>) constants.get("nodes"))
                        .stream()
                                .map(item -> (Map<?, ?>) item)
                                .anyMatch(item -> item.get("type").equals("constant")));

        Map<String, Object> filtered =
                graph.subgraph(
                        COLUMN_B_ID,
                        "upstream",
                        5,
                        20,
                        false,
                        20,
                        (source, target, traversal) -> !source.equals(COLUMN_A_ID));
        Assert.assertEquals(1, ((List<?>) filtered.get("nodes")).size());

        Map<String, Object> limited = graph.subgraph(TABLE_A, "downstream", 5, 2, false, 0, null);
        Assert.assertTrue(((List<?>) limited.get("reasons")).contains("node_limit"));
        Assert.assertTrue(((List<?>) limited.get("reasons")).contains("edge_limit"));
        Assert.assertTrue((Boolean) limited.get("table_self_edges_hidden"));
    }

    @Test
    public void testReportsImpactAssociationsAndShortestPaths() {
        LineageGraph graph = new LineageGraph(documents(), List.of());

        Map<String, Object> impact = graph.impact(TABLE_A, 10, 100);
        Assert.assertEquals(2, impact.get("total"));
        Assert.assertEquals(1L, impact.get("direct"));
        Assert.assertEquals(1L, impact.get("indirect"));
        Assert.assertEquals(List.of(TABLE_B, TABLE_C), impact.get("affected_tables"));
        Assert.assertTrue((Boolean) impact.get("approximation"));

        Map<String, Object> associations = graph.associatedTables(TABLE_B, 100);
        Assert.assertEquals(3, associations.get("total"));
        Assert.assertEquals(true, associations.get("excludes_root"));
        Assert.assertEquals(
                1L,
                ((Map<?, ?>) ((Map<?, ?>) associations.get("summary")).get("upstream"))
                        .get("direct"));

        Map<String, Object> downstream = graph.tablePath(TABLE_A, TABLE_C, "downstream", 100);
        Assert.assertEquals(List.of(TABLE_A, TABLE_B, TABLE_C), downstream.get("path"));
        Assert.assertEquals(2, downstream.get("depth"));
        Map<String, Object> upstream = graph.tablePath(TABLE_C, TABLE_A, "upstream", 100);
        Assert.assertEquals(List.of(TABLE_A, TABLE_B, TABLE_C), upstream.get("path"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> graph.tablePath(COLUMN_A_ID, COLUMN_C_ID, "downstream", 100));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> graph.tablePath(TABLE_A, TABLE_A, "downstream", 100));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> graph.tablePath(TABLE_A, "table:BANK.X", "downstream", 100));
    }

    @Test
    public void testFiltersEvidenceDefinitionsAndValueEdges() {
        LineageGraph graph =
                new LineageGraph(
                        documents(), List.of(), relation -> !"helper".equals(relation.get("path")));

        Assert.assertTrue(graph.valueEdge(COLUMN_A_ID, COLUMN_B_ID));
        Assert.assertTrue(graph.valueEdge(COLUMN_A_ID, COLUMN_B_ID));
        Assert.assertFalse(graph.valueEdge("column:BANK.A::REVIEW", "column:BANK.B::REVIEW"));
        Assert.assertFalse(graph.valueEdge(COLUMN_C_ID, COLUMN_A_ID));
        Assert.assertTrue(
                new LineageGraph(documents(), List.of()).valueEdge(COLUMN_A_ID, COLUMN_B_ID));

        Map<String, Object> tableEvidence = graph.evidence(TABLE_A, "", "", 0, 20, "doc-a");
        Assert.assertTrue(
                ((Number) tableEvidence.get("unfiltered_total")).intValue()
                        > ((Number) tableEvidence.get("total")).intValue());
        Assert.assertTrue(((Number) tableEvidence.get("internal")).longValue() > 0);
        Map<String, Object> exact = graph.evidence(COLUMN_A_ID, COLUMN_A_ID, COLUMN_B_ID, 0, 1, "");
        Assert.assertEquals(1, exact.get("total"));
        Assert.assertNotNull(
                ((Map<?, ?>) ((List<?>) exact.get("items")).get(0)).get("source_display_name"));

        Map<String, Object> tableDefinitions = graph.definitions(TABLE_A, 0, 20, "script-a");
        Assert.assertEquals(5, tableDefinitions.get("unfiltered_total"));
        Assert.assertEquals(4, tableDefinitions.get("total"));
        Map<String, Object> columnDefinitions = graph.definitions(COLUMN_A_ID, 0, 1, "");
        Assert.assertEquals(1, columnDefinitions.get("total"));
    }

    @Test
    public void testExposesFallbackEvidenceAndDeduplicatesReviewByLogicPath() {
        ValueLineageDecider decider =
                new ValueLineageDecider() {
                    public boolean suppliesTargetValue(Map<String, Object> relation) {
                        return true;
                    }

                    public ValueLineageDecision assess(Map<String, Object> relation) {
                        return new ValueLineageDecision(true, "fallback", "parse_failed", "");
                    }
                };
        LineageGraph graph =
                new LineageGraph(
                        List.of(
                                document(
                                        "review",
                                        "review.sql",
                                        List.of(
                                                derivation(
                                                        "BANK.B::ID",
                                                        List.of(
                                                                LineageSource.column(
                                                                        "BANK.A::ID", "p-0"),
                                                                LineageSource.column(
                                                                        "BANK.A::OTHER", "p-1")),
                                                        Map.of(
                                                                "p",
                                                                Map.of(
                                                                        "sql_fragment",
                                                                        "SELECT ( FROM")))))),
                        List.of(),
                        decider);
        Assert.assertTrue(graph.valueEdge(COLUMN_A_ID, COLUMN_B_ID));
        Assert.assertEquals(
                1L,
                graph.issues().stream()
                        .filter(i -> i.code().equals("SQL_ANALYSIS_FALLBACK"))
                        .count());
        LineageIssue issue =
                graph.issues().stream()
                        .filter(i -> i.code().equals("SQL_ANALYSIS_FALLBACK"))
                        .findFirst()
                        .orElseThrow();
        Assert.assertEquals("parse_failed", issue.data().get("reason"));
        Assert.assertEquals("/derivations/0/transform_logic/p", issue.location());
        Map<?, ?> evidence =
                (Map<?, ?>)
                        ((List<?>) graph.evidence(COLUMN_B_ID, "", "", 0, 10, "").get("items"))
                                .get(0);
        Assert.assertEquals(
                true, ((Map<?, ?>) evidence.get("sql_analysis")).get("requires_review"));
        Assert.assertEquals(
                2L, ((Map<?, ?>) graph.stats().get("sql_analysis")).get("requires_review"));

        ValueLineageDecision explicit =
                new ValueLineageDecision(true, "json_explicit", "explicit_sources", "");
        Assert.assertTrue(explicit.suppliesTargetValue());
        Assert.assertEquals("json_explicit", explicit.status());
        Assert.assertEquals("explicit_sources", explicit.reason());
        Assert.assertEquals("", explicit.dialect());
        Assert.assertFalse(explicit.requiresReview());
    }

    private List<LineageDocumentDO> documents() {
        List<LineageDocumentDO> documents = new ArrayList<>();
        documents.add(
                document(
                        "doc-a",
                        "script-a.sql",
                        List.of(
                                derivation(
                                        "BANK.A::ID",
                                        List.of(
                                                LineageSource.column("BANK.EXT::ID", "select-0"),
                                                LineageSource.constant("1", "select-1")),
                                        Map.of(
                                                "select", Map.of("expression", "EXT.ID"),
                                                "select-1", Map.of("expression", "1"))),
                                derivation(
                                        "BANK.A::SELF",
                                        List.of(LineageSource.column("BANK.A::SELF", "select")),
                                        Map.of("select", Map.of("expression", "SELF"))),
                                derivation(
                                        "BANK.A::REVIEW",
                                        List.of(),
                                        Map.of("select", Map.of("expression", "CASE"))),
                                derivation(
                                        "BANK.A::CROSS",
                                        List.of(LineageSource.column("BANK.A::ID", "select")),
                                        Map.of("select", Map.of("expression", "ID"))))));
        documents.add(
                document(
                        "doc-b",
                        "script-b.sql",
                        List.of(
                                derivation(
                                        "BANK.B::ID",
                                        List.of(LineageSource.column("BANK.A::ID", "select")),
                                        Map.of("select", Map.of("expression", "A.ID"))),
                                derivation(
                                        "BANK.B::REVIEW",
                                        List.of(LineageSource.column("BANK.A::REVIEW", "helper")),
                                        Map.of("helper", Map.of("expression", "A.REVIEW"))))));
        documents.add(
                document(
                        "doc-c",
                        "script-c.sql",
                        List.of(
                                derivation(
                                        "BANK.C::ID",
                                        List.of(LineageSource.column("BANK.B::ID", "select")),
                                        Map.of("select", Map.of("expression", "B.ID"))))));
        documents.add(
                document(
                        "doc-x",
                        "script-x.sql",
                        List.of(
                                derivation(
                                        "BANK.X::ID",
                                        List.of(LineageSource.column("BANK.Y::ID", "select")),
                                        Map.of("select", Map.of("expression", "Y.ID"))))));
        documents.add(
                document(
                        "doc-y",
                        "script-y.sql",
                        List.of(
                                derivation(
                                        "BANK.Y::ID",
                                        List.of(LineageSource.column("BANK.X::ID", "select")),
                                        Map.of("select", Map.of("expression", "X.ID"))))));
        documents.add(
                document(
                        "doc-cross",
                        "script-cross.sql",
                        List.of(
                                derivation(
                                        "BANK.A::CROSS",
                                        List.of(LineageSource.column("BANK.A::ID", "select")),
                                        Map.of("select", Map.of("expression", "ID"))))));
        return documents;
    }

    private LineageDocumentDO document(String id, String script, List<Derivation> derivations) {
        return new LineageDocumentDO(
                "1.0", id, script, derivations, Map.of("business_line", "east"));
    }

    private Derivation derivation(
            String target, List<LineageSource> sources, Map<String, Map<String, Object>> logic) {
        return new Derivation(target, sources, logic, Map.of("owner", "test"));
    }
}
