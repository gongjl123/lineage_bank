package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.app.api.impl.lineage.LineageEvidencePageQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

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
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class LineageQueryServiceImplIntegrationTest {
    @Test
    public void testHostPageRequestsKeepMetadataAndBusinessFilters() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var mapping =
                json.readValue(
                        "{\"q\":\"missing\",\"begNum\":2,\"fetchNum\":1}",
                        com.icbc.val.api.lineage.param.LineageMappingQueryParam.class);
        assertEquals(2, queries.tableMappings(mapping).page().getPageNum());
        assertTrue(queries.mappingStatus(mapping).page().getList().isEmpty());
        var tag = new com.icbc.val.api.lineage.param.LineageTagQueryParam();
        tag.setId(ROOT);
        tag.setFetchNum(1);
        assertEquals(3L, queries.businessTags(tag).page().getTotalNum());
        var branch = new com.icbc.val.api.lineage.param.LineageBranchQueryParam();
        branch.setId(ROOT);
        branch.setTag("保函");
        assertFalse(queries.businessBranches(branch).page().getList().isEmpty());
        var businessEvidence =
                new com.icbc.val.api.lineage.param.LineageBusinessEvidenceQueryParam();
        businessEvidence.setId(ROOT);
        assertNotNull(queries.businessEvidence(businessEvidence).page());
        var nodes = new com.icbc.val.api.lineage.param.LineageNodeQueryParam();
        nodes.setKind("column");
        nodes.setFetchNum(1);
        nodes.setBegNum(2);
        var nodePage = queries.nodes(nodes);
        assertEquals(2, nodePage.getPageNum());
        assertEquals(1, nodePage.getList().size());
        var evidence = new com.icbc.val.api.lineage.param.LineageEvidenceQueryParam();
        evidence.setId(ROOT);
        assertNotNull(queries.evidence(evidence).page());
        var definitions = new com.icbc.val.api.lineage.param.LineageDefinitionQueryParam();
        definitions.setId(ROOT);
        assertNotNull(queries.definitions(definitions).page());
        var issues = new com.icbc.val.api.lineage.param.LineageIssueQueryParam();
        issues.setQ("absent");
        assertEquals(0L, queries.issues(issues).getTotalNum());
        var documents = new com.icbc.val.api.lineage.param.LineageDocumentQueryParam();
        documents.setFetchNum(1);
        documents.setBegNum(2);
        var page = store.documents(documents).page();
        assertEquals(1L, page.getTotalNum());
        assertTrue(page.getList().isEmpty());
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private LineageServiceImpl store;
    private LineageQueryServiceImpl queries;
    private SQLiteDataSource source;
    private static final String ROOT = "column:S.ORG::X";

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        store =
                new LineageServiceImpl(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""),
                        new LineageDocumentConverter(
                                new LineageJsonParser(),
                                new LineageSchemaValidator(),
                                new LineageSemanticValidator()),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        queries = new LineageQueryServiceImpl(store);
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            wire(
                    store.importFiles(
                            List.of(
                                    new ImportFile(
                                            BusinessLine.EAST,
                                            "scope.json",
                                            new String(
                                                    stream.readAllBytes(),
                                                    StandardCharsets.UTF_8))),
                            false));
        }
    }

    @After
    public void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    public void testDatabaseQueriesMatchSnapshotWithoutAccessingResidentGraphs() throws Exception {
        var reads =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        source,
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                source),
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        QueryProjectionFixture.prepare(source, store);
        var snapshot = store.snapshot();
        var metadataOnly =
                new com.icbc.val.domain.model.lineage.LineageSnapshot(
                        null,
                        null,
                        Map.of(),
                        snapshot.catalog(),
                        snapshot.catalogVersion(),
                        snapshot.revision());
        var metadataStore =
                (com.icbc.val.api.lineage.LineageService)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {com.icbc.val.api.lineage.LineageService.class},
                                (proxy, method, args) -> {
                                    if ("snapshot".equals(method.getName())) {
                                        return metadataOnly;
                                    }
                                    throw new AssertionError(
                                            "Unexpected snapshot fallback: " + method.getName());
                                });
        var database = new LineageQueryServiceImpl(metadataStore, reads, true, true, true);
        assertEquals(wire(queries.mappingStatus("", 0, 1)), wire(database.mappingStatus("", 0, 1)));
        for (String view : List.of("raw", "mapped")) {
            assertEquals(queries.stats(view), database.stats(view));
            assertEquals(queries.lines(view), database.lines(view));
            for (String q :
                    List.of(
                            "",
                            "source_display_name",
                            "\"target\"",
                            "missing",
                            "%",
                            "_",
                            "' OR 1=1 --")) {
                for (int offset : List.of(0, 1, 100)) {
                    assertEquals(
                            wire(
                                    queries.evidence(
                                            new LineageEvidencePageQueryDO(
                                                    ROOT, "", "", offset, 1, q),
                                            "",
                                            "",
                                            view,
                                            "proven")),
                            wire(
                                    database.evidence(
                                            new LineageEvidencePageQueryDO(
                                                    ROOT, "", "", offset, 1, q),
                                            "",
                                            "",
                                            view,
                                            "proven")));
                    assertEquals(
                            wire(queries.definitions("table:S.ORG", offset, 1, q, view)),
                            wire(database.definitions("table:S.ORG", offset, 1, q, view)));
                    assertEquals(
                            wire(queries.issues("", "", q, offset, 1, view)),
                            wire(database.issues("", "", q, offset, 1, view)));
                }
            }
            for (var entity : snapshot.raw().entityRecords()) {
                String id = String.valueOf(entity.get("id"));
                assertEquals(queries.node(id, view), database.node(id, view));
                for (String direction : List.of("upstream", "downstream", "both")) {
                    for (int depth : List.of(0, 1, 3)) {
                        for (int nodes : List.of(1, 4, 100)) {
                            assertEquals(
                                    queries.graph(
                                            id,
                                            direction,
                                            new LineageTraversalDO(depth, nodes, true, 3),
                                            "",
                                            view),
                                    database.graph(
                                            id,
                                            direction,
                                            new LineageTraversalDO(depth, nodes, true, 3),
                                            "",
                                            view));
                        }
                    }
                }
                assertEquals(queries.impact(id, 3, 100, view), database.impact(id, 3, 100, view));
                assertEquals(
                        queries.associatedTables(id, 100, view),
                        database.associatedTables(id, 100, view));
            }
            assertEquals(
                    queries.tablePath("table:S.A", "table:S.ORG", "downstream", 100, "", view),
                    database.tablePath("table:S.A", "table:S.ORG", "downstream", 100, "", view));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.graph(
                                    ROOT,
                                    "both",
                                    new LineageTraversalDO(3, 1001, false, 1000),
                                    "",
                                    view));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new LineageQueryServiceImpl(store, null, true));
        }
        // A concurrent publication is an explicit retry, never a snapshot fallback.
        try (var connection = source.getConnection();
                var statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE data_state SET revision=revision+1,publication_id='after-query-test'");
        }
        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadVersionException.class,
                () -> database.node(ROOT, "raw"));
        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadVersionException.class,
                () -> database.node(ROOT, "mapped"));
        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadVersionException.class,
                () -> database.stats("raw"));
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
        assertEquals(Long.valueOf(1), stats.documents());
        assertTrue(stats.columns() > 0);
        assertTrue(page.getTotalNum() > 0);
        assertTrue(page.getList().stream().anyMatch(node -> ROOT.equals(node.id())));
        assertEquals(ROOT, queries.node(ROOT, "mapped").id());
        assertTrue(store.clusterStatus().ready());
    }

    @Test
    public void testDetailOnlyModePublishesDocumentAndCatalogRecordsTogether() throws Exception {
        QueryProjectionFixture.prepare(source, store);
        var flag = LineageServiceImpl.class.getDeclaredField("mappedReadEnabled");
        flag.setAccessible(true);
        flag.set(store, false);
        flag = LineageServiceImpl.class.getDeclaredField("detailReadEnabled");
        flag.setAccessible(true);
        flag.set(store, true);
        var reads =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        source,
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                source),
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var database = new LineageQueryServiceImpl(store, reads, false, false, true);
        flag = LineageServiceImpl.class.getDeclaredField("readRepository");
        flag.setAccessible(true);
        flag.set(store, reads);
        store.importFiles(
                List.of(
                        new ImportFile(
                                BusinessLine.EAST,
                                "record-delta.json",
                                """
                {"schema_version":"1.0","dataset_id":"record-delta","script_name":"delta.sql","derivations":[
                  {"target":"S.NEW::ID","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],"transform_logic":{}}]}
                """)),
                false);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.NEW", "target", "S.BUS")));
        store.publishCatalog(patch, store.previewCatalog(patch).previewToken());
        for (String view : List.of("raw", "mapped")) {
            assertEquals(queries.stats(view), database.stats(view));
            assertEquals(queries.lines(view), database.lines(view));
            assertEquals(
                    wire(queries.definitions("table:S.NEW", 0, 20, "", view)),
                    wire(database.definitions("table:S.NEW", 0, 20, "", view)));
            assertEquals(
                    wire(
                            queries.evidence(
                                    new LineageEvidencePageQueryDO(
                                            "table:S.NEW", "", "", 0, 20, ""),
                                    "",
                                    "",
                                    view,
                                    "proven")),
                    wire(
                            database.evidence(
                                    new LineageEvidencePageQueryDO(
                                            "table:S.NEW", "", "", 0, 20, ""),
                                    "",
                                    "",
                                    view,
                                    "proven")));
        }
        assertEquals(
                wire(queries.mappingStatus("", 0, 20)), wire(database.mappingStatus("", 0, 20)));
    }

    @Test
    public void testQueryContractRetainsBothViewsAndBusinessEvidenceScope() {
        for (String view : List.of("raw", "mapped")) {
            assertEquals(4, items(wire(queries.lines(view))).size());
            assertFalse(wire(queries.stats(view)).isEmpty());
            assertTrue(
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
            assertFalse(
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
            assertEquals(ROOT, wire(queries.node(ROOT, view)).get("id"));
            assertEquals(
                    3,
                    ((Number) total(wire(queries.businessTags("", 0, 20, ROOT, view)))).intValue());
            assertEquals(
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
            assertEquals(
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
            assertFalse(wire(queries.businessBranches(ROOT, "保函", 0, 20, view)).isEmpty());
            assertFalse(wire(queries.businessEvidence(ROOT, 0, 20, view)).isEmpty());
            assertTrue(
                    (Boolean)
                            wire(queries.graph(
                                            ROOT,
                                            "both",
                                            new LineageTraversalDO(3, 120, false, 1000),
                                            "保函",
                                            view))
                                    .get("valueLineage"));
            assertFalse(
                    (Boolean)
                            wire(queries.graph(
                                            "table:S.ORG",
                                            "upstream",
                                            new LineageTraversalDO(3, 120, false, 1000),
                                            "",
                                            view))
                                    .get("valueLineage"));
            assertFalse(wire(queries.impact("table:S.A", 10, 500, view)).isEmpty());
            assertFalse(wire(queries.associatedTables("table:S.ORG", 500, view)).isEmpty());
            assertFalse(
                    wire(queries.tablePath(
                                    "table:S.A", "table:S.ORG", "downstream", 500, "保函", view))
                            .isEmpty());
            assertFalse(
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
            assertEquals(1, ((Number) total(evidence)).intValue());
            assertEquals("p1", items(evidence).get(0).get("path"));
            assertTrue(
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
            assertFalse(wire(queries.definitions(ROOT, 0, 20, "", view)).isEmpty());
            assertFalse(
                    wire(queries.evidence(
                                    new LineageEvidencePageQueryDO(ROOT, "", "", 0, 20, ""),
                                    "",
                                    "",
                                    view,
                                    "proven"))
                            .isEmpty());
        }
        assertEquals(0, ((Number) total(wire(queries.tableMappings("", 0, 10)))).intValue());
        assertFalse(wire(queries.mappingStatus("", 0, 10)).isEmpty());
    }

    @Test
    public void testInvalidQueriesAreRejectedWithoutChangingTheSnapshot() {
        var before = store.snapshot();
        assertThrows(IllegalArgumentException.class, () -> wire(queries.stats("invalid")));
        assertThrows(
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
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.graph(
                                        ROOT,
                                        "invalid",
                                        new LineageTraversalDO(3, 120, false, 1000),
                                        "",
                                        "raw")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.tablePath(
                                        "table:S.A", "table:S.ORG", "both", 500, "", "mapped")));
        assertThrows(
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
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.evidence(
                                        new LineageEvidencePageQueryDO(ROOT, "", "", 0, 20, ""),
                                        "",
                                        "",
                                        "raw",
                                        "invalid")));
        assertThrows(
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
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                queries.graph(
                                        ROOT,
                                        "both",
                                        new LineageTraversalDO(3, 120, false, 1000),
                                        "missing",
                                        "mapped")));
        assertSame(before, store.snapshot());
    }

    @Test
    public void testIssueQueriesKeepFilteringAndPagingAndPinnedReadsKeepTheirRevision() {
        wire(
                store.importFiles(
                        List.of(
                                new ImportFile(
                                        BusinessLine.EAST,
                                        "issue.json",
                                        """
                {"schema_version":"1.0","dataset_id":"issue","script_name":"issue.sql",
                 "derivations":[{"target":"S.ISSUE::X","sources":[],"transform_logic":{"p":{"expression":"1"}}}]}
                """)),
                        false));
        for (String view : List.of("raw", "mapped")) {
            var issues = items(wire(queries.issues("", "", "issue", 0, 200, view)));
            assertFalse(issues.isEmpty());
            var issue = issues.get(0);
            assertFalse(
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
            assertTrue(items(wire(queries.issues("", "", "not-present", 0, 200, view))).isEmpty());
        }
        var pinned = store.pinSnapshot();
        try {
            assertEquals(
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
