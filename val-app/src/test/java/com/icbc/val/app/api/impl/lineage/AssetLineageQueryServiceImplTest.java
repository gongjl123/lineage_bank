package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageQueryServiceImplTest {
    @Test
    public void testUpstreamTablesAcrossSchemasAndLimits() {
        var result = assets.upstreamTables(" app ", " org ", 8);
        Assert.assertEquals(2, result.matchedTableCount());
        Assert.assertEquals(List.of("Q.A", "Q.B", "Q.ODS", "Q.RAW", "S.A", "S.B", "S.ODS", "S.RAW"), result.upstreamTables());
        Assert.assertFalse(result.truncated());
        var limited = assets.upstreamTables("APP", "ORG", 2);
        Assert.assertTrue(limited.truncated());
        Assert.assertEquals(2, limited.upstreamTables().size());
        Assert.assertEquals(0, assets.upstreamTables("APP", "UNKNOWN", 1).matchedTableCount());
        Assert.assertTrue(assets.upstreamTables("APP", "RAW", 1).upstreamTables().isEmpty());
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.upstreamTables(" ", "ORG", 10));
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.upstreamTables("APP", null, 10));
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.upstreamTables("APP", "ORG", 0));
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.upstreamTables("APP", "ORG", 50001));
    }

    @Test
    public void testHostPageParametersResolveCandidatesAndPageSummaryRelations() {
        var param = new com.icbc.val.api.lineage.param.AssetLineagePageParam();
        param.setTableEnName("ORG");
        param.setFetchNum(1);
        param.setBegNum(2);
        var candidates = assets.resolve(param);
        Assert.assertEquals("ambiguous", candidates.status());
        Assert.assertEquals(3L, candidates.page().getTotalNum());
        Assert.assertEquals(2, candidates.page().getPageNum());
        Assert.assertEquals(1, candidates.page().getList().size());
        var candidateSummary = assets.summary(param);
        equal(candidates, candidateSummary.resolution());
        Assert.assertNull(candidateSummary.data());
        param.setNodeId(candidates.page().getList().get(0).id());
        param.setBegNum(1);
        var selectedSummary = assets.summary(param);
        Assert.assertEquals("unique", selectedSummary.resolution().status());
        Assert.assertNotNull(selectedSummary.data());
        Assert.assertEquals(param.getNodeId(), selectedSummary.data().table().id());
        param.setNodeId("");
        param.setBelongApp("APP");
        param.setDbSchema("S");
        param.setBegNum(1);
        var summary = assets.summary(param);
        Assert.assertEquals("unique", summary.resolution().status());
        Assert.assertEquals(1, summary.data().relations().getPageSize());
        param.setBegNum(100);
        var beyond = assets.summary(param).data().relations();
        Assert.assertTrue(beyond.getList().isEmpty());
        Assert.assertEquals(summary.data().relations().getTotalNum(), beyond.getTotalNum());
        var tags = new com.icbc.val.api.lineage.param.AssetLineageTagQueryParam();
        tags.setTableEnName("ORG");
        tags.setBelongApp("APP");
        tags.setDbSchema("S");
        tags.setFieldName("X");
        tags.setFetchNum(1);
        Assert.assertEquals(1, assets.businessTags(tags).data().page().getPageSize());
    }

    private LineageServiceImpl store;
    private AssetLineageQueryServiceImpl assets;
    private final List<ImportFile> files = new ArrayList<>();
    private CatalogBundle catalog;

    @Before
    public void setup() throws Exception {
        var metadata =
                new DqcMetadataCatalog(
                        true,
                        List.of(
                                new DqcTable("1", "APP", "S", "ORG", "机构表", "1", "Y"),
                                new DqcTable("2", "OTHER", "S", "ORG", "另一应用", "1", "Y")),
                        List.of(new DqcColumn("1", "1", "X", "机构编号", "1")));
        catalog = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty(), metadata);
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

    private void equal(Object expected, Object actual) {
        var json = new ObjectMapper();
        Assert.assertEquals(json.valueToTree(expected), json.valueToTree(actual));
    }

    @Test
    public void testOptionalConditionsDisambiguateAndNeverPickTheFirstTable() {
        var before = store.snapshot();
        for (String view : List.of("raw", "mapped")) {
            var any = identity(" org ", null, " ", view);
            var all = assets.resolve(any, 0, 1);
            Assert.assertEquals("ambiguous", all.status());
            Assert.assertEquals(3, all.page().getTotalNum());
            Assert.assertNull(all.selected());
            Assert.assertEquals(1, all.page().getList().size());
            Assert.assertEquals(1, assets.resolve(any, 1, 1).page().getList().size());
            Assert.assertEquals(
                    2,
                    assets.resolve(identity("ORG", "APP", "", view), 0, 50).page().getTotalNum());
            Assert.assertEquals(
                    2, assets.resolve(identity("ORG", "", "S", view), 0, 50).page().getTotalNum());
            var unique = assets.resolve(identity("ORG", " app ", " s ", view), 0, 50);
            Assert.assertEquals("unique", unique.status());
            Assert.assertEquals("机构表", unique.selected().chineseName());
            var chosen = new AssetLineageTableParam("ORG", "", "", unique.selected().id(), view);
            Assert.assertEquals("unique", assets.resolve(chosen, 0, 50).status());
            Assert.assertEquals(
                    "not_found", assets.resolve(identity("OR", "", "", view), 0, 50).status());
            Assert.assertEquals(
                    "not_found", assets.resolve(identity("ORG", "APP", "Z", view), 0, 50).status());
            Assert.assertNull(assets.summary(any, 0, 20).data());
            var secondPage = assets.summary(any, 1, 1);
            equal(assets.resolve(any, 1, 1), secondPage.resolution());
            Assert.assertNull(secondPage.data());
            var beyond = assets.summary(any, 100, 1);
            Assert.assertEquals("ambiguous", beyond.resolution().status());
            Assert.assertEquals(3L, beyond.resolution().page().getTotalNum());
            Assert.assertTrue(beyond.resolution().page().getList().isEmpty());
            Assert.assertNull(beyond.data());
            Assert.assertNull(
                    assets.graph(any, "", "both", new LineageTraversalDO(1, 120, false, 1000))
                            .data());
            Assert.assertNull(assets.businessTags(any, "X", "", 0, 20).data());
            Assert.assertNull(
                    assets.businessLineage(
                                    any,
                                    "X",
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(1, 120, false, 1000),
                                    "proven")
                            .data());
        }
        Assert.assertSame(before, store.snapshot());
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
        Assert.assertTrue(summary.hasLineage());
        Assert.assertEquals(205, summary.upstreamCount());
        Assert.assertEquals(0, summary.downstreamCount());
        Assert.assertEquals(205, summary.directRelationCount());
        Assert.assertEquals(1, summary.fieldCount());
        Assert.assertEquals(1, summary.relatedFieldCount());
        Assert.assertEquals(205L, summary.relations().getTotalNum());
        Assert.assertEquals(5, summary.relations().getList().size());
        Assert.assertEquals("upstream", summary.relations().getList().get(0).direction());
        Assert.assertTrue(assets.summary(identity, 220, 20).data().relations().getList().isEmpty());
        var graph =
                assets.graph(identity, "", "upstream", new LineageTraversalDO(1, 5, false, 10))
                        .data();
        Assert.assertTrue(graph.truncated());
        Assert.assertEquals(205, assets.summary(identity, 0, 1).data().directRelationCount());
    }

    @Test
    public void testMappedOriginalAndBusinessNamesUseOneRootAndFieldTagsRetainSemantics()
            throws Exception {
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
        catalog = catalog.merge(patch);
        store.close();
        store = LineageQueryFixture.store(files, catalog);
        assets = new AssetLineageQueryServiceImpl(store, new LineageQueryServiceImpl(store));
        var original = identity("ORG", "APP", "S", "mapped");
        var business = identity("BIZ", "APP", "S", "mapped");
        Assert.assertEquals(
                assets.resolve(original, 0, 50).selected().id(),
                assets.resolve(business, 0, 50).selected().id());
        Assert.assertEquals(
                "S.BIZ", assets.summary(original, 0, 50).data().table().qualifiedName());
        Assert.assertTrue(assets.resolve(business, 0, 50).selected().id().startsWith("table:"));
        Assert.assertEquals(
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
            Assert.assertEquals("column", field.level());
            Assert.assertEquals(
                    3L, assets.businessTags(identity, "X", "", 0, 20).data().page().getTotalNum());
            Assert.assertEquals(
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
            Assert.assertEquals(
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
        Assert.assertTrue(upstream.downstreamCount() > 0);
        Assert.assertTrue(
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
        Assert.assertTrue(assets.summary(original, 0, 50).data().downstreamCount() > 0);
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
        Assert.assertEquals("unique", empty.resolution().status());
        Assert.assertFalse(empty.data().hasLineage());
        Assert.assertEquals(0, empty.data().relatedFieldCount());
        Assert.assertEquals(
                "not_found",
                assets.summary(identity("ABSENT", "", "", "mapped"), 0, 50).resolution().status());
        var identity = identity("ORG", "APP", "S", "mapped");
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.resolve(null, 0, 50));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> assets.resolve(identity(" ", "", "", "mapped"), 0, 50));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> assets.resolve(identity("ORG", "", "", "bad"), 0, 50));
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.resolve(identity, -1, 50));
        Assert.assertThrows(IllegalArgumentException.class, () -> assets.resolve(identity, 0, 201));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.resolve(
                                new AssetLineageTableParam("ORG", "APP", "S", "other", "mapped"),
                                0,
                                50));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "ABSENT",
                                "both",
                                new LineageTraversalDO(1, 120, false, 1000)));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> assets.businessTags(identity, " ", "", 0, 20));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.businessLineage(
                                identity,
                                "X",
                                " ",
                                "both",
                                new LineageTraversalDO(1, 120, false, 1000),
                                "proven"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "",
                                "invalid",
                                new LineageTraversalDO(1, 120, false, 1000)));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity, "", "both", new LineageTraversalDO(0, 120, false, 1000)));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        assets.graph(
                                identity,
                                "",
                                "both",
                                new LineageTraversalDO(1, 1001, false, 1000)));
        Assert.assertThrows(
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
        files.add(new ImportFile(new ImportScope(application, schema, 1), filename, content, null));
        if (store != null) {
            store.close();
        }
        store = LineageQueryFixture.store(files, catalog);
        assets = new AssetLineageQueryServiceImpl(store, new LineageQueryServiceImpl(store));
    }
}
