package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.domain.model.lineage.query.LineageReadPageDO;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadAssetQueriesTest {
    @Mock private LineageService store;
    @Mock private LineageReadRepository reads;
    @Mock private LineageReadRepository.ReadSession raw;
    @Mock private LineageReadRepository.ReadSession mapped;
    private LineageReadAssetQueries queries;

    @Before
    public void setup() {
        var revision = new DatabaseRevision("test", 1, 1, 0, "publication");
        when(store.snapshot())
                .thenReturn(new LineageSnapshot(null, null, Map.of(), null, 0, revision));
        when(raw.mapped()).thenReturn(mapped);
        when(mapped.display(anyMap(), any())).thenAnswer(call -> call.getArgument(0));
        when(reads.read(eq(revision), any()))
                .thenAnswer(
                        invocation -> {
                            Function<LineageReadRepository.ReadSession, Object> query =
                                    invocation.getArgument(1);
                            return query.apply(raw);
                        });
        queries = new LineageReadAssetQueries(store, reads, true);
    }

    @Test
    public void testUpstreamTablesPagesCandidatesAndUsesSharedIncomingEdges() {
        String first = "table:@APP@S.ROOT";
        String second = "table:@APP@Q.ROOT";
        String common = "table:@APP@S.SHARED";
        when(mapped.search(any())).thenAnswer(call -> {
            LineageNodeSearchDO query = call.getArgument(0);
            Assert.assertEquals("APP", query.application());
            Assert.assertEquals("ROOT", query.name());
            String id = query.offset() == 0 ? first : second;
            return new LineageReadPageDO<>(2, query.offset(), List.of(new LineageProjectionRecordDO(id, Map.of())));
        });
        when(mapped.neighbors(any())).thenAnswer(call -> {
            com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO query = call.getArgument(0);
            Assert.assertEquals("upstream", query.direction());
            var rows = new java.util.ArrayList<com.icbc.val.domain.model.lineage.query.LineageNeighborDO>();
            for (String id : query.ids()) {
                String source = id.equals(common) ? first : common;
                rows.add(new com.icbc.val.domain.model.lineage.query.LineageNeighborDO(source, id, 1));
            }
            return new LineageReadPageDO<>(rows.size(), 0, rows);
        });
        var service = new AssetLineageQueryServiceImpl(store, null, reads, false, true);
        var result = service.upstreamTables("APP", "ROOT", 2);
        Assert.assertEquals(2, result.matchedTableCount());
        Assert.assertEquals(List.of("S.ROOT", "S.SHARED"), result.upstreamTables());
        Assert.assertFalse(result.truncated());
        verify(reads, times(1)).read(any(), any());
        verify(mapped, times(2)).neighbors(any());
    }

    @Test
    public void testUpstreamTablesRejectsIncompleteCandidatePage() {
        when(mapped.search(any())).thenReturn(new LineageReadPageDO<>(1, 0, List.of()));
        Assert.assertThrows(IllegalStateException.class, () -> queries.upstreamTables("APP", "ROOT", 1));
    }

    @Test
    public void testSummaryPagesSameNameCandidatesBeforeComputingStatistics() {
        var row =
                new LineageProjectionRecordDO(
                        "table:APP.S.ORG",
                        Map.of(
                                "id",
                                "table:APP.S.ORG",
                                "type",
                                "table",
                                "name",
                                "ORG",
                                "qualified_name",
                                "S.ORG"));
        when(mapped.search(any())).thenReturn(new LineageReadPageDO<>(51, 50, List.of(row)));
        var result =
                queries.summary(new AssetLineageTableParam("ORG", "", "", "", "mapped"), 50, 50);
        Assert.assertEquals("ambiguous", result.resolution().status());
        Assert.assertEquals(51L, result.resolution().page().getTotalNum());
        Assert.assertEquals(2, result.resolution().page().getPageNum());
        Assert.assertEquals(row.id(), result.resolution().page().getList().get(0).id());
        Assert.assertNull(result.data());
        verify(mapped).search(argThat(query -> query.offset() == 50 && query.limit() == 50));
        verify(mapped).display(anyMap(), any());
        verifyNoMoreInteractions(mapped);
    }

    @Test
    public void testSummaryEmptyCandidatePageKeepsMatchingTotal() {
        when(mapped.search(any())).thenReturn(new LineageReadPageDO<>(51, 100, List.of()));
        var result =
                queries.summary(new AssetLineageTableParam("ORG", "", "", "", "mapped"), 100, 50);
        Assert.assertEquals("ambiguous", result.resolution().status());
        Assert.assertEquals(51L, result.resolution().page().getTotalNum());
        Assert.assertEquals(3, result.resolution().page().getPageNum());
        Assert.assertTrue(result.resolution().page().getList().isEmpty());
        Assert.assertNull(result.data());
    }

    @Test
    public void testSummarySelectedCandidateReturnsItsStatistics() {
        String id = "table:APP.S.ORG";
        var row =
                new LineageProjectionRecordDO(
                        id,
                        Map.of(
                                "id",
                                id,
                                "type",
                                "table",
                                "name",
                                "ORG",
                                "qualified_name",
                                "S.ORG",
                                "field_count",
                                4,
                                "upstream_count",
                                0,
                                "downstream_count",
                                0));
        when(mapped.search(any(LineageNodeSearchDO.class)))
                .thenReturn(new LineageReadPageDO<>(1, 0, List.of(row)));
        when(mapped.relatedFieldCount(id)).thenReturn(2L);
        var result =
                queries.summary(new AssetLineageTableParam("ORG", "", "", id, "mapped"), 0, 50);
        Assert.assertEquals("unique", result.resolution().status());
        Assert.assertEquals(id, result.data().table().id());
        Assert.assertEquals(4L, result.data().fieldCount());
        Assert.assertEquals(2L, result.data().relatedFieldCount());
        Assert.assertTrue(result.data().hasLineage());
        verify(mapped)
                .search(argThat(query -> query.selectedId().equals(id) && query.offset() == 0));
    }

    @Test
    public void testResolveUniqueTableBeyondLastPageStillSelectsIt() {
        var row =
                new LineageProjectionRecordDO(
                        "table:S.ORG", Map.of("id", "table:S.ORG", "type", "table"));
        when(mapped.search(any()))
                .thenReturn(
                        new LineageReadPageDO<>(1, 50, List.of()),
                        new LineageReadPageDO<>(1, 0, List.of(row)));
        var result =
                queries.resolve(
                        new AssetLineageTableParam("ORG", "FSIS", "S", "", "mapped"), 50, 50);
        Assert.assertEquals("unique", result.status());
        Assert.assertTrue(result.page().getList().isEmpty());
        Assert.assertEquals(row.id(), result.selected().id());
        verify(mapped)
                .search(
                        argThat(
                                query ->
                                        query.offset() == 0
                                                && query.limit() == 1
                                                && "FSIS".equals(query.application())));
    }

    @Test
    public void testFieldLookupRejectsMissingOrAmbiguousNames() {
        var row = new LineageProjectionRecordDO("column:S.ORG::ID", Map.of());
        when(mapped.search(any()))
                .thenReturn(
                        new LineageReadPageDO<>(1, 0, List.of(row)),
                        new LineageReadPageDO<>(0, 0, List.of()),
                        new LineageReadPageDO<>(2, 0, List.of(row)));
        Assert.assertEquals(row.id(), queries.field("table:S.ORG", "ID"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> queries.field("table:S.ORG", "MISSING"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> queries.field("table:S.ORG", "DUPLICATE"));
        verify(mapped)
                .search(
                        argThat(
                                query ->
                                        "column".equals(query.kind())
                                                && "table:S.ORG".equals(query.parentId())
                                                && "ID".equals(query.name())));
    }

    @Test
    public void testSummaryCombinesUpstreamAndDownstreamPageWithinSameRead() {
        String id = "table:S.ORG";
        var root =
                new LineageProjectionRecordDO(
                        id,
                        Map.of(
                                "id",
                                id,
                                "type",
                                "table",
                                "field_count",
                                2,
                                "upstream_count",
                                1,
                                "downstream_count",
                                1));
        when(mapped.search(any())).thenReturn(new LineageReadPageDO<>(1, 0, List.of(root)));
        when(mapped.neighbors(any()))
                .thenAnswer(
                        call -> {
                            com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO query =
                                    call.getArgument(0);
                            var edge =
                                    "upstream".equals(query.direction())
                                            ? new com.icbc.val.domain.model.lineage.query
                                                    .LineageNeighborDO("table:S.UP", id, 1)
                                            : new com.icbc.val.domain.model.lineage.query
                                                    .LineageNeighborDO(id, "table:S.DOWN", 1);
                            return new LineageReadPageDO<>(1, 0, List.of(edge));
                        });
        when(mapped.nodes(anyList()))
                .thenReturn(
                        List.of(
                                new LineageProjectionRecordDO(
                                        "table:S.UP", Map.of("id", "table:S.UP", "type", "table")),
                                new LineageProjectionRecordDO(
                                        "table:S.DOWN",
                                        Map.of("id", "table:S.DOWN", "type", "table"))));
        Assert.assertNotNull(
                queries.summary(new AssetLineageTableParam("ORG", "", "", id, "mapped"), 0, 50)
                        .data());
        verify(mapped).nodes(List.of("table:S.UP", "table:S.DOWN"));
        verify(reads).read(any(), any());
    }
}
