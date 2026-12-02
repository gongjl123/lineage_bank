package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.app.api.impl.lineage.LineageEvidencePageQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryServiceImplTest {
    @Mock private LineageReadRepository reads;
    @Mock private LineageReadRepository.ReadSession session;

    @Test
    public void testOnDemandGraphUsesOnePublishedVersionForRawMappedAndBusinessViews() {
        var selected = onDemandQueries();
        for (String view : List.of("raw", "mapped")) {
            Assert.assertEquals(ROOT, selected.node(ROOT, view).id());
            Assert.assertEquals(
                    1,
                    selected.nodes(
                                    new LineageNodeFilterDO("", "column", "", "all", ""),
                                    0,
                                    20,
                                    "",
                                    "",
                                    view)
                            .getTotalNum());
            Assert.assertEquals(
                    1,
                    selected.nodes(
                                    new LineageNodeFilterDO("", "column", "", "all", ""),
                                    0,
                                    20,
                                    "保函",
                                    "",
                                    view)
                            .getTotalNum());
            Assert.assertFalse(
                    selected.graph(ROOT, "both", new LineageTraversalDO(0, 20, false, 20), "", view)
                            .nodes()
                            .isEmpty());
            Assert.assertFalse(
                    selected.graph(
                                    ROOT,
                                    "both",
                                    new LineageTraversalDO(0, 20, false, 20),
                                    "保函",
                                    view)
                            .nodes()
                            .isEmpty());
            Assert.assertNotNull(selected.impact(ROOT, 0, 20, view));
            Assert.assertNotNull(selected.associatedTables("table:S.ORG", 20, view));
            Assert.assertNotNull(
                    selected.tablePath("table:S.ORG", "table:S.A", "upstream", 20, "", view));
            Assert.assertNotNull(
                    selected.tablePath("table:S.ORG", "table:S.A", "upstream", 20, "保函", view));
            Assert.assertNotNull(
                    selected.businessLineage(
                            ROOT,
                            "保函",
                            "upstream",
                            new LineageTraversalDO(0, 20, false, 20),
                            view,
                            "legacy"));
        }
        verify(reads, atLeastOnce()).read(eq(store.snapshot().revision()), any());
        verify(session, atLeastOnce()).business(argThat(context -> "保函".equals(context.tag())));
    }

    @Test
    public void testOnDemandRecordsKeepPageFiltersAndReadStoredAggregates() {
        var selected = onDemandQueries();
        for (String view : List.of("raw", "mapped")) {
            Assert.assertNotNull(selected.stats(view));
            Assert.assertNotNull(selected.lines(view));
            Assert.assertEquals(1, selected.issues("", "", "filter", 20, 20, view).getTotalNum());
            Assert.assertEquals(
                    1, selected.definitions(ROOT, 20, 20, "filter", view).page().getTotalNum());
            Assert.assertEquals(
                    1,
                    selected.evidence(
                                    new LineageEvidencePageQueryDO(ROOT, "", "", 0, 20, ""),
                                    "保函",
                                    ROOT,
                                    view,
                                    "proven")
                            .page()
                            .getTotalNum());
            Assert.assertEquals(
                    1, selected.businessTags("filter", 20, 20, ROOT, view).page().getTotalNum());
            Assert.assertEquals(
                    1, selected.businessBranches(ROOT, "保函", 20, 20, view).page().getTotalNum());
            Assert.assertEquals(
                    1, selected.businessEvidence(ROOT, 20, 20, view).page().getTotalNum());
        }
        Assert.assertEquals(1, selected.mappingStatus("filter", 0, 20).page().getTotalNum());
        verify(session)
                .records(
                        argThat(query -> {
                            boolean matchesDefinition = query.kind() == LineageRecordQueryDO.Kind.DEFINITION
                                    && "raw".equals(query.view());
                            return matchesDefinition && query.offset() == 20 && query.limit() == 20
                                    && "filter".equals(query.text());
                        }));
    }

    private boolean matchesNeighborDirection(LineageNeighborQueryDO query) {
        return ("upstream".equals(query.direction()) && query.ids().contains("table:S.ORG"))
                || ("downstream".equals(query.direction()) && query.ids().contains("table:S.A"));
    }

    private LineageQueryServiceImpl onDemandQueries() {
        when(reads.read(eq(store.snapshot().revision()), any()))
                .thenAnswer(
                        call ->
                                ((java.util.function.Function<
                                                        LineageReadRepository.ReadSession, Object>)
                                                call.getArgument(1))
                                        .apply(session));
        lenient().when(session.mapped()).thenReturn(session);
        lenient().when(session.business(any())).thenReturn(session);
        lenient().when(session.display(anyMap(), any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(session.resolve(anyString())).thenAnswer(call -> call.getArgument(0));
        lenient().when(session.revision()).thenReturn(store.snapshot().revision());
        lenient()
                .when(session.nodes(anyList()))
                .thenAnswer(
                        call -> {
                            List<String> ids = call.getArgument(0);
                            return ids.stream()
                                    .map(
                                            id ->
                                                    new LineageProjectionRecordDO(
                                                            id, store.snapshot().raw().node(id)))
                                    .toList();
                        });
        lenient()
                .when(session.search(any()))
                .thenReturn(
                        new LineageReadPageDO<>(
                                1,
                                0,
                                List.of(
                                        new LineageProjectionRecordDO(
                                                ROOT, store.snapshot().raw().node(ROOT)))));
        lenient()
                .when(session.neighbors(any()))
                .thenAnswer(
                        call -> {
                            LineageNeighborQueryDO query = call.getArgument(0);
                            if ("table".equals(query.level()) && matchesNeighborDirection(query)) {
                                return new LineageReadPageDO<>(
                                        1,
                                        0,
                                        List.of(
                                                new LineageNeighborDO(
                                                        "table:S.A", "table:S.ORG", 1)));
                            }
                            return new LineageReadPageDO<>(0, 0, List.of());
                        });
        lenient()
                .when(session.businessSummary())
                .thenReturn(Map.of("tag", "保函", "candidate_branch_count", 0));
        lenient().when(session.businessPlan()).thenReturn(Map.of());
        lenient()
                .when(session.records(any()))
                .thenAnswer(
                        call -> {
                            LineageRecordQueryDO query = call.getArgument(0);
                            Map<String, Object> detail =
                                    switch (query.kind()) {
                                        case STATS -> store.snapshot().raw().stats();
                                        case LINES -> Map.of("items", List.of());
                                        case MAPPING_SUMMARY -> Map.of("matched", 1);
                                        default ->
                                                Map.of(
                                                        "id",
                                                        "item",
                                                        "tag",
                                                        "保函",
                                                        "source",
                                                        "column:S.A::X",
                                                        "target",
                                                        ROOT);
                                    };
                            return new LineageRecordPageDO(
                                    1,
                                    4,
                                    2,
                                    1,
                                    1,
                                    query.offset(),
                                    List.of(new LineageProjectionRecordDO("item", detail)),
                                    Map.of("matched", 1L));
                        });
        return new LineageQueryServiceImpl(store, reads, false, false, false, false, "on-demand");
    }

    @Test
    public void testHostPageRequestsKeepMetadataAndBusinessFilters() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var mapping =
                json.readValue(
                        "{\"q\":\"missing\",\"begNum\":2,\"fetchNum\":1}",
                        com.icbc.val.api.lineage.param.LineageMappingQueryParam.class);
        Assert.assertEquals(2, queries.tableMappings(mapping).page().getPageNum());
        Assert.assertTrue(queries.mappingStatus(mapping).page().getList().isEmpty());
        var tag = new com.icbc.val.api.lineage.param.LineageTagQueryParam();
        tag.setId(ROOT);
        tag.setFetchNum(1);
        Assert.assertEquals(3L, queries.businessTags(tag).page().getTotalNum());
        var branch = new com.icbc.val.api.lineage.param.LineageBranchQueryParam();
        branch.setId(ROOT);
        branch.setTag("保函");
        Assert.assertFalse(queries.businessBranches(branch).page().getList().isEmpty());
        var businessEvidence =
                new com.icbc.val.api.lineage.param.LineageBusinessEvidenceQueryParam();
        businessEvidence.setId(ROOT);
        Assert.assertNotNull(queries.businessEvidence(businessEvidence).page());
        var nodes = new com.icbc.val.api.lineage.param.LineageNodeQueryParam();
        nodes.setKind("column");
        nodes.setFetchNum(1);
        nodes.setBegNum(2);
        var nodePage = queries.nodes(nodes);
        Assert.assertEquals(2, nodePage.getPageNum());
        Assert.assertEquals(1, nodePage.getList().size());
        var evidence = new com.icbc.val.api.lineage.param.LineageEvidenceQueryParam();
        evidence.setId(ROOT);
        Assert.assertNotNull(queries.evidence(evidence).page());
        var definitions = new com.icbc.val.api.lineage.param.LineageDefinitionQueryParam();
        definitions.setId(ROOT);
        Assert.assertNotNull(queries.definitions(definitions).page());
        var issues = new com.icbc.val.api.lineage.param.LineageIssueQueryParam();
        issues.setQ("absent");
        Assert.assertEquals(0L, queries.issues(issues).getTotalNum());
    }

    private LineageServiceImpl store;
    private LineageQueryServiceImpl queries;
    private final java.util.ArrayList<ImportFile> files = new java.util.ArrayList<>();
    private static final String ROOT = "column:S.ORG::X";

    @Before
    public void setup() throws Exception {
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            add(
                    new ImportFile(
                            BusinessLine.EAST,
                            "scope.json",
                            new String(stream.readAllBytes(), StandardCharsets.UTF_8)));
        }
    }

    private void add(ImportFile file) {
        files.add(file);
        if (store != null) {
            store.close();
        }
        store =
                LineageQueryFixture.store(
                        files,
                        new com.icbc.val.domain.model.lineage.catalog.CatalogBundle(
                                TableNameMapper.empty(), NameDictionary.empty()));
        queries = new LineageQueryServiceImpl(store);
    }

    @After
    public void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    public void testCallersCanUseTypedFieldsWithoutStringKeysOrCasts() {
        var stats = queries.stats("mapped");
        var page =
                queries.nodes(
                        new LineageNodeFilterDO("", "column", "", "all", ""),
                        0,
                        200,
                        "",
                        "east",
                        "mapped");
        Assert.assertEquals(Long.valueOf(1), stats.documents());
        Assert.assertTrue(stats.columns() > 0);
        Assert.assertTrue(page.getTotalNum() > 0);
        Assert.assertTrue(page.getList().stream().anyMatch(node -> ROOT.equals(node.id())));
        Assert.assertEquals(ROOT, queries.node(ROOT, "mapped").id());
    }

    @Test
    public void testQueryContractRetainsBothViewsAndBusinessEvidenceScope() {
        for (String view : List.of("raw", "mapped")) {
            Assert.assertEquals(4, items(wire(queries.lines(view))).size());
            Assert.assertFalse(wire(queries.stats(view)).isEmpty());
            Assert.assertTrue(
                    ((Number)
                                            total(
                                                    wire(
                                                            queries.nodes(
                                                                    new LineageNodeFilterDO(
                                                                            "", "column", "", "all",
                                                                            ""),
                                                                    0,
                                                                    200,
                                                                    "",
                                                                    "east",
                                                                    view))))
                                    .intValue()
                            > 0);
            Assert.assertFalse(
                    items(
                                    wire(
                                            queries.nodes(
                                                    new LineageNodeFilterDO(
                                                            "", "column", "", "all", ""),
                                                    0,
                                                    200,
                                                    "保函",
                                                    "east",
                                                    view)))
                            .isEmpty());
            Assert.assertEquals(ROOT, wire(queries.node(ROOT, view)).get("id"));
            Assert.assertEquals(
                    3,
                    ((Number) total(wire(queries.businessTags("", 0, 20, ROOT, view)))).intValue());
            Assert.assertEquals(
                    4,
                    ((List<?>)
                                    wire(queries.businessUpstream(
                                                    ROOT,
                                                    "保函",
                                                    new LineageTraversalDO(3, 120, false, 1000),
                                                    view,
                                                    "proven"))
                                            .get("nodes"))
                            .size());
            Assert.assertEquals(
                    5,
                    ((List<?>)
                                    wire(queries.businessLineage(
                                                    ROOT,
                                                    "保函",
                                                    "upstream",
                                                    new LineageTraversalDO(3, 120, false, 1000),
                                                    view,
                                                    "legacy"))
                                            .get("nodes"))
                            .size());
            Assert.assertFalse(wire(queries.businessBranches(ROOT, "保函", 0, 20, view)).isEmpty());
            Assert.assertFalse(wire(queries.businessEvidence(ROOT, 0, 20, view)).isEmpty());
            Assert.assertTrue(
                    (Boolean)
                            wire(queries.graph(
                                            ROOT,
                                            "both",
                                            new LineageTraversalDO(3, 120, false, 1000),
                                            "保函",
                                            view))
                                    .get("valueLineage"));
            Assert.assertFalse(
                    (Boolean)
                            wire(queries.graph(
                                            "table:S.ORG",
                                            "upstream",
                                            new LineageTraversalDO(3, 120, false, 1000),
                                            "",
                                            view))
                                    .get("valueLineage"));
            Assert.assertFalse(wire(queries.impact("table:S.A", 10, 500, view)).isEmpty());
            Assert.assertFalse(wire(queries.associatedTables("table:S.ORG", 500, view)).isEmpty());
            Assert.assertFalse(
                    wire(queries.tablePath(
                                    "table:S.A", "table:S.ORG", "downstream", 500, "保函", view))
                            .isEmpty());
            Assert.assertFalse(
                    wire(queries.tablePath("table:S.A", "table:S.ORG", "downstream", 500, "", view))
                            .isEmpty());
            var evidence =
                    wire(
                            queries.evidence(
                                    new LineageEvidencePageQueryDO(
                                            "column:S.ODS::X",
                                            "column:S.A::X",
                                            "column:S.ODS::X",
                                            0,
                                            20,
                                            ""),
                                    "保函",
                                    ROOT,
                                    view,
                                    "proven"));
            Assert.assertEquals(1, ((Number) total(evidence)).intValue());
            Assert.assertEquals("p1", items(evidence).get(0).get("path"));
            Assert.assertTrue(
                    items(
                                    wire(
                                            queries.evidence(
                                                    new LineageEvidencePageQueryDO(
                                                            "column:S.ODS::X",
                                                            "column:S.A::X",
                                                            "column:S.ODS::X",
                                                            0,
                                                            20,
                                                            "p3"),
                                                    "保函",
                                                    ROOT,
                                                    view,
                                                    "proven")))
                            .isEmpty());
            Assert.assertFalse(wire(queries.definitions(ROOT, 0, 20, "", view)).isEmpty());
            Assert.assertFalse(
                    wire(queries.evidence(
                                    new LineageEvidencePageQueryDO(ROOT, "", "", 0, 20, ""),
                                    "",
                                    "",
                                    view,
                                    "proven"))
                            .isEmpty());
        }
        Assert.assertEquals(0, ((Number) total(wire(queries.tableMappings("", 0, 10)))).intValue());
        Assert.assertFalse(wire(queries.mappingStatus("", 0, 10)).isEmpty());
    }

    @Test
    public void testInvalidQueriesAreRejectedWithoutChangingTheSnapshot() {
        var before = store.snapshot();
        Assert.assertThrows(IllegalArgumentException.class, () -> wire(queries.stats("invalid")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.nodes(
                                        new LineageNodeFilterDO("", "table", "", "all", ""),
                                        0,
                                        201,
                                        "",
                                        "east",
                                        "raw")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.graph(
                                        ROOT,
                                        "invalid",
                                        new LineageTraversalDO(3, 120, false, 1000),
                                        "",
                                        "raw")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.tablePath(
                                        "table:S.A", "table:S.ORG", "both", 500, "", "mapped")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.businessLineage(
                                        ROOT,
                                        "保函",
                                        "both",
                                        new LineageTraversalDO(3, 120, false, 1000),
                                        "raw",
                                        "invalid")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.evidence(
                                        new LineageEvidencePageQueryDO(ROOT, "", "", 0, 20, ""),
                                        "",
                                        "",
                                        "raw",
                                        "invalid")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.nodes(
                                        new LineageNodeFilterDO("", "table", "", "all", ""),
                                        0,
                                        20,
                                        "missing",
                                        "east",
                                        "mapped")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.graph(
                                        ROOT,
                                        "both",
                                        new LineageTraversalDO(3, 120, false, 1000),
                                        "missing",
                                        "mapped")));
        Assert.assertSame(before, store.snapshot());
    }

    @Test
    public void testIssueQueriesKeepFilteringAndPagingAndPinnedReadsKeepTheirRevision() {
        add(
                new ImportFile(
                        BusinessLine.EAST,
                        "issue.json",
                        """
                {"schema_version":"1.0","dataset_id":"issue","script_name":"issue.sql",
                 "derivations":[{"target":"S.ISSUE::X","sources":[],"transform_logic":{"p":{"expression":"1"}}}]}
                """));
        for (String view : List.of("raw", "mapped")) {
            var issues = items(wire(queries.issues("", "", "issue", 0, 200, view)));
            Assert.assertFalse(issues.isEmpty());
            var issue = issues.get(0);
            Assert.assertFalse(
                    items(
                                    wire(
                                            queries.issues(
                                                    issue.get("code").toString(),
                                                    issue.get("severity").toString(),
                                                    "issue",
                                                    0,
                                                    200,
                                                    view)))
                            .isEmpty());
            Assert.assertTrue(
                    items(wire(queries.issues("", "", "not-present", 0, 200, view))).isEmpty());
        }
        var pinned = store.pinSnapshot();
        try {
            Assert.assertEquals(
                    pinned.documents().size(),
                    ((List<?>) wire(queries.lines("mapped")).get("items"))
                            .stream()
                                    .mapToLong(
                                            row ->
                                                    ((Number) ((Map<?, ?>) row).get("documents"))
                                                            .longValue())
                                    .sum());
        } finally {
            store.unpinSnapshot();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> result) {
        if (result.containsKey("page")) {
            return (List<Map<String, Object>>) ((Map<?, ?>) result.get("page")).get("list");
        }
        return (List<Map<String, Object>>)
                result.get(result.containsKey("list") ? "list" : "items");
    }

    private Object total(Map<String, Object> result) {
        return result.containsKey("page")
                ? ((Map<?, ?>) result.get("page")).get("totalNum")
                : result.get("totalNum");
    }

    /** Compare the HTTP representation, including numeric JSON types, with the legacy assertions. */
    private static java.util.Map<String, Object> wire(Object value) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            return mapper.readValue(
                    mapper.writeValueAsBytes(value),
                    new com.fasterxml.jackson.core.type.TypeReference<
                            java.util.Map<String, Object>>() {});
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }
}
