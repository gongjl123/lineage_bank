package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RunWith(MockitoJUnitRunner.class)
public class SearchPagingIntegrationTest {
    private LineageGraph graph() {
        return new LineageGraph(
                List.of(
                        new LineageDocumentDO(
                                "1",
                                "one",
                                "one.sql",
                                List.of(
                                        new Derivation(
                                                "A.T::IDX",
                                                List.of(
                                                        LineageSource.column("Z.T::ID", "p"),
                                                        LineageSource.column("A.T::ID", "p"),
                                                        LineageSource.constant("A.T", "p")),
                                                Map.of(),
                                                Map.of())),
                                Map.of("business_line", "east")),
                        new LineageDocumentDO(
                                "1",
                                "two",
                                "two.sql",
                                List.of(new Derivation("Z.T::ID", List.of(), Map.of(), Map.of())),
                                Map.of("business_line", "ybt"))),
                List.of());
    }

    @SuppressWarnings("unchecked")
    private List<String> ids(Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("items"))
                .stream().map(item -> String.valueOf(item.get("id"))).toList();
    }

    @Test
    public void testRetainsExactNamePriorityAndStableQualifiedNameTies() {
        LineageGraph graph = graph();
        Assert.assertEquals(
                List.of("column:A.T::ID", "column:Z.T::ID", "column:A.T::IDX"),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("id", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)));
        Assert.assertEquals(
                List.of("column:A.T::ID", "column:A.T::IDX", "column:Z.T::ID"),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)));
        LineageGraph tied =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1",
                                        "tied",
                                        "tied.sql",
                                        List.of(
                                                new Derivation(
                                                        "CONST:A.T::X",
                                                        List.of(LineageSource.constant("A.T", "p")),
                                                        Map.of(),
                                                        Map.of())),
                                        Map.of())),
                        List.of());
        String constant =
                tied.relationRecordsForStorage().stream()
                        .map(row -> String.valueOf(row.get("source")))
                        .filter(id -> id.startsWith("constant:"))
                        .findFirst()
                        .orElseThrow();
        List<String> ordered =
                ids(
                        tied.search(
                                new LineageNodeFilterDO("", "all", "", "all", ""),
                                0,
                                100,
                                "",
                                null,
                                id -> true));
        Assert.assertEquals(ordered.indexOf("table:CONST:A.T") + 1, ordered.indexOf(constant));
        Assert.assertEquals(
                List.of(constant),
                ids(
                        tied.search(
                                new LineageNodeFilterDO("", "all", "", "all", ""),
                                ordered.indexOf(constant),
                                1,
                                "",
                                null,
                                id -> true)));
    }

    @Test
    public void testPreservesEmptyNamePriorityOnlyForRawEmptyQueries() {
        LineageGraph graph =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1",
                                        "empty",
                                        "empty.sql",
                                        List.of(
                                                new Derivation(
                                                        "Z.::X",
                                                        List.of(LineageSource.constant("", "p")),
                                                        Map.of(),
                                                        Map.of()),
                                                new Derivation(
                                                        "A.T::ID", List.of(), Map.of(), Map.of())),
                                        Map.of())),
                        List.of());
        Assert.assertEquals(
                List.of("table:Z.", "table:A.T"),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "table", "", "all", ""),
                                0,
                                10,
                                "",
                                null)));
        Assert.assertEquals(
                List.of("table:A.T", "table:Z."),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "table", "", "all", ""),
                                0,
                                10,
                                "",
                                null,
                                id -> true)));
    }

    @Test
    public void testCountsAllMatchesWhileRespectingFiltersAndExtremePages() {
        LineageGraph graph = graph();
        Assert.assertEquals(
                List.of("column:A.T::IDX"),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "column", "A", "defined", ""),
                                0,
                                10,
                                "east",
                                Set.of("column:A.T::IDX", "column:Z.T::ID"))));
        Assert.assertEquals(
                List.of("column:A.T::ID"),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "column", "", "external", "table:A.T"),
                                0,
                                10,
                                "",
                                null)));
        Map<String, Object> negative =
                graph.search(
                        new LineageNodeFilterDO(null, "column", null, null, null),
                        -2,
                        1,
                        null,
                        null);
        Assert.assertEquals(3, negative.get("total"));
        Assert.assertEquals(-2, negative.get("offset"));
        Assert.assertEquals(List.of("column:A.T::ID"), ids(negative));
        for (int offset : new int[] {0, 3, Integer.MAX_VALUE}) {
            Map<String, Object> page =
                    graph.search(
                            new LineageNodeFilterDO("", "column", "", "all", ""),
                            offset,
                            0,
                            "",
                            null);
            Assert.assertEquals(3, page.get("total"));
            Assert.assertEquals(List.of(), page.get("items"));
        }
        Assert.assertEquals(
                List.of(),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                -1,
                                "",
                                null)));
        Assert.assertEquals(
                List.of(),
                ids(
                        graph.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                Integer.MAX_VALUE,
                                Integer.MAX_VALUE,
                                "",
                                null)));
        Assert.assertEquals(
                0,
                graph.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                Set.of())
                        .get("total"));
        Assert.assertThrows(
                UnsupportedOperationException.class,
                () -> ((List<?>) negative.get("items")).clear());
    }

    @Test
    public void testSearchOrdersBelongToTheirOwnSnapshot() {
        LineageGraph previous = graph();
        LineageGraph replacement =
                new LineageGraph(
                        List.of(
                                new LineageDocumentDO(
                                        "1",
                                        "new",
                                        "new.sql",
                                        List.of(
                                                new Derivation(
                                                        "NEW.T::FIELD",
                                                        List.of(),
                                                        Map.of(),
                                                        Map.of())),
                                        Map.of())),
                        List.of());
        Assert.assertEquals(
                3,
                previous.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)
                        .get("total"));
        Assert.assertEquals(
                List.of("column:NEW.T::FIELD"),
                ids(
                        replacement.search(
                                new LineageNodeFilterDO("", "column", "", "all", ""),
                                0,
                                10,
                                "",
                                null)));
        Assert.assertTrue(
                ids(previous.search(
                                new LineageNodeFilterDO("NEW", "all", "", "all", ""),
                                0,
                                10,
                                "",
                                null))
                        .isEmpty());
    }
}
