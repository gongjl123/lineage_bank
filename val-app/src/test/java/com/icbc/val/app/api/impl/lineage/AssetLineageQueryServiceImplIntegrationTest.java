package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class AssetLineageQueryServiceImplIntegrationTest {
    @Test
    public void testHostPageParametersResolveCandidatesAndPageSummaryRelations() {
        var param = new com.icbc.val.api.lineage.param.AssetLineagePageParam();
        param.setTableEnName("ORG");
        param.setFetchNum(1);
        param.setBegNum(2);
        var candidates = assets.resolve(param);
        assertEquals("ambiguous", candidates.status());
        assertEquals(3L, candidates.page().getTotalNum());
        assertEquals(2, candidates.page().getPageNum());
        assertEquals(1, candidates.page().getList().size());
        var candidateSummary = assets.summary(param);
        equal(candidates, candidateSummary.resolution());
        assertNull(candidateSummary.data());
        param.setNodeId(candidates.page().getList().get(0).id());
        param.setBegNum(1);
        var selectedSummary = assets.summary(param);
        assertEquals("unique", selectedSummary.resolution().status());
        assertNotNull(selectedSummary.data());
        assertEquals(param.getNodeId(), selectedSummary.data().table().id());
        param.setNodeId("");
        param.setBelongApp("APP");
        param.setDbSchema("S");
        param.setBegNum(1);
        var summary = assets.summary(param);
        assertEquals("unique", summary.resolution().status());
        assertEquals(1, summary.data().relations().getPageSize());
        param.setBegNum(100);
        var beyond = assets.summary(param).data().relations();
        assertTrue(beyond.getList().isEmpty());
        assertEquals(summary.data().relations().getTotalNum(), beyond.getTotalNum());
        var tags = new com.icbc.val.api.lineage.param.AssetLineageTagQueryParam();
        tags.setTableEnName("ORG");
        tags.setBelongApp("APP");
        tags.setDbSchema("S");
        tags.setFieldName("X");
        tags.setFetchNum(1);
        assertEquals(1, assets.businessTags(tags).data().page().getPageSize());
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private LineageServiceImpl store;
    private AssetLineageQueryServiceImpl assets;
    private SQLiteDataSource source;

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
        var metadata =
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                new DqcTable("1", "APP", "S", "ORG", "机构表", "1", "Y"),
                                new DqcTable("2", "OTHER", "S", "ORG", "另一应用", "1", "Y")),
                        List.of(new DqcColumn("1", "1", "X", "机构编号", "1")));
        var field = LineageServiceImpl.class.getDeclaredField("dqcRepository");
        field.setAccessible(true);
        field.set(store, (DqcMetadataRepository) () -> metadata);
        store.publishMetadata(store.previewMetadata().previewToken());
        assets = new AssetLineageQueryServiceImpl(store, new LineageQueryServiceImpl(store));
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            add("APP", "S", "s.json", json);
            add("APP", "Q", "q.json", json.replace("S.", "Q."));
            add("OTHER", "S", "other.json", json);
        }
    }

    @After
    public void close() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    public void testDatabaseSearchResolutionAndSummaryMatchPublishedSnapshot() throws Exception {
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
        var query = new LineageQueryServiceImpl(metadataStore, reads, true, true, true, true);
        for (String view : List.of("raw", "mapped")) {
            equal(new LineageQueryServiceImpl(store).lines(view), query.lines(view));
            equal(new LineageQueryServiceImpl(store).stats(view), query.stats(view));
        }
        var database =
                new AssetLineageQueryServiceImpl(metadataStore, query, reads, true, true, true);
        var businessOnly =
                new AssetLineageQueryServiceImpl(
                        metadataStore,
                        new LineageQueryServiceImpl(
                                metadataStore, reads, false, false, false, true),
                        reads,
                        false,
                        false,
                        true);
        for (String view : List.of("raw", "mapped")) {
            assertAssetPages(database, view);
            var identity = identity("ORG", "APP", "S", view);
            equal(
                    assets.businessTags(identity, "X", "", 0, 1),
                    database.businessTags(identity, "X", "", 0, 1));
            equal(
                    assets.businessTags(identity, "X", "", 0, 1),
                    businessOnly.businessTags(identity, "X", "", 0, 1));
            for (String scope : List.of("proven", "legacy")) {
                equal(
                        assets.businessLineage(
                                identity,
                                "X",
                                "保函",
                                "upstream",
                                new LineageTraversalDO(3, 20, true, 20),
                                scope),
                        database.businessLineage(
                                identity,
                                "X",
                                "保函",
                                "upstream",
                                new LineageTraversalDO(3, 20, true, 20),
                                scope));
            }
            equal(
                    assets.businessLineage(
                            identity,
                            "X",
                            "保函",
                            "upstream",
                            new LineageTraversalDO(3, 20, true, 20),
                            "proven"),
                    businessOnly.businessLineage(
                            identity,
                            "X",
                            "保函",
                            "upstream",
                            new LineageTraversalDO(3, 20, true, 20),
                            "proven"));
            equal(
                    assets.graph(identity, "X", "both", new LineageTraversalDO(2, 10, true, 5)),
                    database.graph(identity, "X", "both", new LineageTraversalDO(2, 10, true, 5)));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.graph(
                                    identity,
                                    "absent",
                                    "both",
                                    new LineageTraversalDO(2, 10, true, 5)));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.resolve(
                                    new AssetLineageTableParam(
                                            "ORG", "", "", "table:invalid", view),
                                    0,
                                    1));
            var old = new LineageQueryServiceImpl(store);
            for (String q : List.of("", "机构", "编号", "另一", "org", "%", "_", "x' OR 1=1 --")) {
                for (String kind : List.of("all", "table", "column")) {
                    for (int offset : List.of(0, 2, 100)) {
                        equal(
                                old.nodes(
                                        new LineageNodeFilterDO(q, kind, "", "all", ""),
                                        offset,
                                        2,
                                        "",
                                        "",
                                        view),
                                query.nodes(
                                        new LineageNodeFilterDO(q, kind, "", "all", ""),
                                        offset,
                                        2,
                                        "",
                                        "",
                                        view));
                    }
                }
            }
        }
    }

    private void assertAssetPages(AssetLineageQueryServiceImpl database, String view) throws Exception {
        for (String app : List.of("", "app", "OTHER")) {
            for (String schema : List.of("", "s", "Q", "missing")) {
                var identity = identity(" org ", app, schema, view);
                for (int offset : List.of(0, 1, 100)) {
                    equal(
                            assets.resolve(identity, offset, 1),
                            database.resolve(identity, offset, 1));
                    equal(
                            assets.summary(identity, offset, 1),
                            database.summary(identity, offset, 1));
                    var summary = database.summary(identity, offset, 1);
                    equal(database.resolve(identity, offset, 1), summary.resolution());
                    if (!"unique".equals(summary.resolution().status())) {
                        assertNull(summary.data());
                    }
                }
            }
        }
    }

    private void equal(Object expected, Object actual) {
        var json = new ObjectMapper();
        assertEquals(json.valueToTree(expected), json.valueToTree(actual));
    }

    @Test
    public void testOptionalConditionsDisambiguateAndNeverPickTheFirstTable() {
        var before = store.snapshot();
        for (String view : List.of("raw", "mapped")) {
            var any = identity(" org ", null, " ", view);
            var all = assets.resolve(any, 0, 1);
            assertEquals("ambiguous", all.status());
            assertEquals(3, all.page().getTotalNum());
            assertNull(all.selected());
            assertEquals(1, all.page().getList().size());
            assertEquals(1, assets.resolve(any, 1, 1).page().getList().size());
            assertEquals(
                    2,
                    assets.resolve(identity("ORG", "APP", "", view), 0, 50).page().getTotalNum());
            assertEquals(
                    2, assets.resolve(identity("ORG", "", "S", view), 0, 50).page().getTotalNum());
            var unique = assets.resolve(identity("ORG", " app ", " s ", view), 0, 50);
            assertEquals("unique", unique.status());
            assertEquals("机构表", unique.selected().chineseName());
            var chosen = new AssetLineageTableParam("ORG", "", "", unique.selected().id(), view);
            assertEquals("unique", assets.resolve(chosen, 0, 50).status());
            assertEquals("not_found", assets.resolve(identity("OR", "", "", view), 0, 50).status());
            assertEquals(
                    "not_found", assets.resolve(identity("ORG", "APP", "Z", view), 0, 50).status());
            assertNull(assets.summary(any, 0, 20).data());
            var secondPage = assets.summary(any, 1, 1);
            equal(assets.resolve(any, 1, 1), secondPage.resolution());
            assertNull(secondPage.data());
            var beyond = assets.summary(any, 100, 1);
            assertEquals("ambiguous", beyond.resolution().status());
            assertEquals(3L, beyond.resolution().page().getTotalNum());
            assertTrue(beyond.resolution().page().getList().isEmpty());
            assertNull(beyond.data());
            assertNull(
                    assets.graph(any, "", "both", new LineageTraversalDO(1, 120, false, 1000))
                            .data());
            assertNull(assets.businessTags(any, "X", "", 0, 20).data());
            assertNull(
                    assets.businessLineage(
                                    any,
                                    "X",
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(1, 120, false, 1000),
                                    "proven")
                            .data());
        }
        assertSame(before, store.snapshot());
    }

    @Test
    public void testSummaryCountsAllDirectRelationsEvenWhenThePageIsSmall() throws Exception {
        var sources = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 205; i++) {
            sources.add(Map.of("kind", "column", "ref", "INPUT.T_" + i + "::ID", "path", "p"));
        }
        String document =
                new ObjectMapper()
                        .writeValueAsString(
                                Map.of(
                                        "schema_version",
                                        "1.0",
                                        "dataset_id",
                                        "many",
                                        "script_name",
                                        "many.sql",
                                        "derivations",
                                        List.of(
                                                Map.of(
                                                        "target",
                                                        "S.MANY::ID",
                                                        "sources",
                                                        sources,
                                                        "transform_logic",
                                                        Map.of()))));
        add("APP", "S", "many.json", document);
        var identity = identity("MANY", "APP", "S", "mapped");
        var summary = assets.summary(identity, 200, 20).data();
        assertTrue(summary.hasLineage());
        assertEquals(205, summary.upstreamCount());
        assertEquals(0, summary.downstreamCount());
        assertEquals(205, summary.directRelationCount());
        assertEquals(1, summary.fieldCount());
        assertEquals(1, summary.relatedFieldCount());
        assertEquals(205L, summary.relations().getTotalNum());
        assertEquals(5, summary.relations().getList().size());
        assertEquals("upstream", summary.relations().getList().get(0).direction());
        assertTrue(assets.summary(identity, 220, 20).data().relations().getList().isEmpty());
        var graph =
                assets.graph(identity, "", "upstream", new LineageTraversalDO(1, 5, false, 10))
                        .data();
        assertTrue(graph.truncated());
        assertEquals(205, assets.summary(identity, 0, 1).data().directRelationCount());
    }

    @Test
    public void testMappedOriginalAndBusinessNamesUseOneRootAndFieldTagsRetainSemantics()
            throws Exception {
        QueryProjectionFixture.prepare(source, store);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(
                                Map.of(
                                        "source",
                                        "S.ORG",
                                        "target",
                                        "S.BIZ",
                                        "source_application",
                                        "APP",
                                        "target_application",
                                        "APP",
                                        "sheets",
                                        List.of("asset-test"))));
        store.publishCatalog(patch, store.previewCatalog(patch).previewToken());
        var original = identity("ORG", "APP", "S", "mapped");
        var business = identity("BIZ", "APP", "S", "mapped");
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
        var database =
                new AssetLineageQueryServiceImpl(
                        store,
                        new LineageQueryServiceImpl(store, reads, true, true),
                        reads,
                        true,
                        true);
        for (var identity : List.of(original, business)) {
            for (int offset : List.of(0, 100)) {
                equal(assets.resolve(identity, offset, 1), database.resolve(identity, offset, 1));
                equal(assets.summary(identity, offset, 1), database.summary(identity, offset, 1));
                equal(
                        assets.graph(
                                identity,
                                "X",
                                "upstream",
                                new LineageTraversalDO(3, 120, false, 1000)),
                        database.graph(
                                identity,
                                "X",
                                "upstream",
                                new LineageTraversalDO(3, 120, false, 1000)));
            }
        }
        assertEquals(
                assets.resolve(original, 0, 50).selected().id(),
                assets.resolve(business, 0, 50).selected().id());
        assertEquals("S.BIZ", assets.summary(original, 0, 50).data().table().qualifiedName());
        assertTrue(assets.resolve(business, 0, 50).selected().id().startsWith("table:"));
        assertEquals(
                "not_found", assets.resolve(identity("BIZ", "APP", "S", "raw"), 0, 50).status());
        for (String view : List.of("raw", "mapped")) {
            var identity = identity("ORG", "APP", "S", view);
            var field =
                    assets.graph(
                                    identity,
                                    "x",
                                    "upstream",
                                    new LineageTraversalDO(3, 120, false, 1000))
                            .data();
            assertEquals("column", field.level());
            assertEquals(
                    3L, assets.businessTags(identity, "X", "", 0, 20).data().page().getTotalNum());
            assertEquals(
                    4,
                    assets.businessLineage(
                                    identity,
                                    "X",
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(3, 120, false, 1000),
                                    "proven")
                            .data()
                            .nodes()
                            .size());
            assertEquals(
                    5,
                    assets.businessLineage(
                                    identity,
                                    "X",
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(3, 120, false, 1000),
                                    "legacy")
                            .data()
                            .nodes()
                            .size());
        }
        var upstream = assets.summary(identity("A", "APP", "S", "mapped"), 0, 50).data();
        assertTrue(upstream.downstreamCount() > 0);
        assertTrue(
                upstream.relations().getList().stream()
                        .anyMatch(row -> "downstream".equals(row.direction())));
        add(
                "APP",
                "S",
                "new.json",
                """
                {"schema_version":"1.0","dataset_id":"new","script_name":"new.sql","derivations":[
                  {"target":"S.NEW::ID","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],"transform_logic":{}}]}
                """);
        equal(assets.summary(original, 0, 50), database.summary(original, 0, 50));
    }

    @Test
    public void
            testATableWithoutRelationsIsDifferentFromAMissingTableAndInvalidRequestsAreRejected()
                    throws Exception {
        add(
                "APP",
                "S",
                "empty.json",
                """
                {"schema_version":"1.0","dataset_id":"empty","script_name":"empty.sql","derivations":[
                  {"target":"S.EMPTY::ID","sources":[],"transform_logic":{}}]}
                """);
        var empty = assets.summary(identity("EMPTY", "APP", "S", "mapped"), 0, 50);
        assertEquals("unique", empty.resolution().status());
        assertFalse(empty.data().hasLineage());
        assertEquals(0, empty.data().relatedFieldCount());
        assertEquals(
                "not_found",
                assets.summary(identity("ABSENT", "", "", "mapped"), 0, 50).resolution().status());
        var identity = identity("ORG", "APP", "S", "mapped");
        assertThrows(IllegalArgumentException.class, () -> assets.resolve(null, 0, 50));
        assertThrows(
                IllegalArgumentException.class,
                () -> assets.resolve(identity(" ", "", "", "mapped"), 0, 50));
        assertThrows(
                IllegalArgumentException.class,
                () -> assets.resolve(identity("ORG", "", "", "bad"), 0, 50));
        assertThrows(IllegalArgumentException.class, () -> assets.resolve(identity, -1, 50));
        assertThrows(IllegalArgumentException.class, () -> assets.resolve(identity, 0, 201));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.resolve(
                                new AssetLineageTableParam("ORG", "APP", "S", "other", "mapped"),
                                0,
                                50));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "ABSENT",
                                "both",
                                new LineageTraversalDO(1, 120, false, 1000)));
        assertThrows(
                IllegalArgumentException.class,
                () -> assets.businessTags(identity, " ", "", 0, 20));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.businessLineage(
                                identity,
                                "X",
                                " ",
                                "both",
                                new LineageTraversalDO(1, 120, false, 1000),
                                "proven"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "",
                                "invalid",
                                new LineageTraversalDO(1, 120, false, 1000)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity, "", "both", new LineageTraversalDO(0, 120, false, 1000)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "",
                                "both",
                                new LineageTraversalDO(1, 1001, false, 1000)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.businessLineage(
                                identity,
                                "X",
                                "保函",
                                "both",
                                new LineageTraversalDO(1, 120, false, 1000),
                                "invalid"));
    }

    private AssetLineageTableParam identity(String table, String app, String schema, String view) {
        return new AssetLineageTableParam(table, app, schema, "", view);
    }

    private void add(String application, String schema, String filename, String content) {
        store.importFiles(
                List.of(
                        new ImportFile(
                                new ImportScope(application, schema, store.metadata().version()),
                                filename,
                                content,
                                null)),
                false);
    }
}
