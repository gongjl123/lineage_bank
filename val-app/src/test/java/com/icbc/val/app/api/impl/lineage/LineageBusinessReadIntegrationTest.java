package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.app.api.impl.lineage.LineageEvidencePageQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;

public class LineageBusinessReadIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private SQLiteDataSource source;
    private LineageServiceImpl store;
    private static final String ROOT = "column:S.ORG::X";
    private static final String MID = "column:S.ODS::X";

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        store =
                new LineageServiceImpl(
                        LineageLocalStorage.open(source, "sqlite", ""),
                        new LineageDocumentConverter(
                                new LineageJsonParser(),
                                new LineageSchemaValidator(),
                                new LineageSemanticValidator()),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            store.importFiles(
                    List.of(
                            new ImportFile(
                                    BusinessLine.EAST,
                                    "business.json",
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
    }

    @After
    public void close() {
        store.close();
    }

    private LineageQueryServiceImpl database() {
        var snapshot = store.snapshot();
        var metadataOnly =
                new LineageSnapshot(
                        null,
                        null,
                        Map.of(),
                        snapshot.catalog(),
                        snapshot.catalogVersion(),
                        snapshot.revision());
        var proxy =
                (LineageService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {LineageService.class},
                                (p, m, a) -> {
                                    if ("snapshot".equals(m.getName())) {
                                        return metadataOnly;
                                    }
                                    throw new AssertionError(
                                            "Unexpected resident graph access: " + m.getName());
                                });
        var reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        return new LineageQueryServiceImpl(proxy, reads, true, true, true, true);
    }

    private void equal(Object expected, Object actual) {
        try {
            assertEquals(
                    json.readTree(json.writeValueAsBytes(expected)),
                    json.readTree(json.writeValueAsBytes(actual)));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void testMetadataAndTaggedSearchMatchWithoutResidentGraphs() throws Exception {
        QueryProjectionFixture.prepare(source, store);
        var old = new LineageQueryServiceImpl(store);
        var database = database();
        for (String view : List.of("raw", "mapped")) {
            for (String root : List.of("", ROOT, MID, "table:S.ORG", "table:S.A")) {
                for (String q : List.of("", "保", "%", "_", "' OR 1=1 --")) {
                    for (int offset : List.of(0, 1, 100)) {
                        equal(
                                old.businessTags(q, offset, 1, root, view),
                                database.businessTags(q, offset, 1, root, view));
                    }
                }
            }
            for (String root : List.of(ROOT, MID, "table:S.ORG", "table:S.ODS")) {
                for (int offset : List.of(0, 1, 100)) {
                    equal(
                            old.businessEvidence(root, offset, 1, view),
                            database.businessEvidence(root, offset, 1, view));
                    for (String tag : List.of("保函", "信用证", "unknown", "")) {
                        equal(
                                old.businessBranches(root, tag, offset, 1, view),
                                database.businessBranches(root, tag, offset, 1, view));
                    }
                }
            }
            assertTaggedSearch(old, database, view);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> database.businessTags("", 0, 1, "missing", view));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.nodes(
                                    new LineageNodeFilterDO("", "all", "", "all", ""),
                                    0,
                                    1,
                                    "unknown",
                                    "",
                                    view));
        }
    }

    private void assertTaggedSearch(
            LineageQueryServiceImpl old,
            LineageQueryServiceImpl database,
            String view) throws Exception {
        for (String q : List.of("", "ORG", "保函", "%")) {
            for (String kind : List.of("all", "table", "column")) {
                for (int offset : List.of(0, 2, 100)) {
                    equal(
                            old.nodes(
                                    new LineageNodeFilterDO(q, kind, "", "all", ""),
                                    offset,
                                    2,
                                    "保函",
                                    "",
                                    view),
                            database.nodes(
                                    new LineageNodeFilterDO(q, kind, "", "all", ""),
                                    offset,
                                    2,
                                    "保函",
                                    "",
                                    view));
                }
            }
        }
    }

    @Test
    public void testFieldProofsGraphsAnnotationsAndSelectedEvidenceMatch() throws Exception {
        QueryProjectionFixture.prepare(source, store);
        var old = new LineageQueryServiceImpl(store);
        var database = database();
        for (String view : List.of("raw", "mapped")) {
            for (String direction : List.of("upstream", "downstream", "both")) {
                for (String mode : List.of("proven", "legacy")) {
                    for (int depth : List.of(0, 1, 3, 8)) {
                        for (int nodes : List.of(1, 4, 20)) {
                            for (boolean constants : List.of(false, true)) {
                                equal(
                                        old.businessLineage(
                                                ROOT,
                                                "保函",
                                                direction,
                                                new LineageTraversalDO(depth, nodes, constants, 3),
                                                view,
                                                mode),
                                        database.businessLineage(
                                                ROOT,
                                                "保函",
                                                direction,
                                                new LineageTraversalDO(depth, nodes, constants, 3),
                                                view,
                                                mode));
                            }
                        }
                    }
                }
            }
            assertEquals(
                    4,
                    database.businessLineage(
                                    ROOT,
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(3, 20, false, 20),
                                    view,
                                    "proven")
                            .nodes()
                            .size());
            assertEquals(
                    5,
                    database.businessLineage(
                                    ROOT,
                                    "保函",
                                    "upstream",
                                    new LineageTraversalDO(3, 20, false, 20),
                                    view,
                                    "legacy")
                            .nodes()
                            .size());
            for (String root : List.of(ROOT, "table:S.ORG", "table:S.A")) {
                for (String direction : List.of("upstream", "downstream", "both")) {
                    equal(
                            old.graph(
                                    root,
                                    direction,
                                    new LineageTraversalDO(3, 20, true, 20),
                                    "保函",
                                    view),
                            database.graph(
                                    root,
                                    direction,
                                    new LineageTraversalDO(3, 20, true, 20),
                                    "保函",
                                    view));
                }
            }
            equal(
                    old.tablePath("table:S.A", "table:S.ORG", "downstream", 100, "保函", view),
                    database.tablePath("table:S.A", "table:S.ORG", "downstream", 100, "保函", view));
            assertSelectedEvidence(old, database, view);
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.businessLineage(
                                    ROOT,
                                    "unknown",
                                    "both",
                                    new LineageTraversalDO(2, 20, true, 20),
                                    view,
                                    "proven"));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            database.businessLineage(
                                    "table:S.ORG",
                                    "保函",
                                    "both",
                                    new LineageTraversalDO(2, 20, true, 20),
                                    view,
                                    "proven"));
            equal(
                    old.evidence(
                            new LineageEvidencePageQueryDO(ROOT, "", "", 0, 1, ""),
                            "unknown",
                            ROOT,
                            view,
                            "proven"),
                    database.evidence(
                            new LineageEvidencePageQueryDO(ROOT, "", "", 0, 1, ""),
                            "unknown",
                            ROOT,
                            view,
                            "proven"));
        }
    }

    private void assertSelectedEvidence(
            LineageQueryServiceImpl old,
            LineageQueryServiceImpl database,
            String view) throws Exception {
        for (String id : List.of(ROOT, MID, "table:S.ODS")) {
            for (String mode : List.of("proven", "legacy")) {
                for (String q : List.of("", "p", "%")) {
                    for (int offset : List.of(0, 1, 100)) {
                        equal(
                                old.evidence(
                                        new LineageEvidencePageQueryDO(
                                                id, "", "", offset, 1, q),
                                        "保函",
                                        ROOT,
                                        view,
                                        mode),
                                database.evidence(
                                        new LineageEvidencePageQueryDO(
                                                id, "", "", offset, 1, q),
                                        "保函",
                                        ROOT,
                                        view,
                                        mode));
                    }
                }
            }
        }
    }

    @Test
    public void testMergedMappingFallsBackAndQuotedLabelsStayLiteral() throws Exception {
        var document =
                Map.of(
                        "schema_version",
                        "1.0",
                        "dataset_id",
                        "quoted",
                        "script_name",
                        "quoted.sql",
                        "derivations",
                        List.of(
                                Map.of(
                                        "target",
                                        "S.QUOTED::X",
                                        "sources",
                                        List.of(
                                                Map.of(
                                                        "kind", "column", "ref", "S.A::X", "path",
                                                        "p")),
                                        "transform_logic",
                                        Map.of(
                                                "p",
                                                Map.of(
                                                        "YWGSBM",
                                                        "O'Reilly_%!",
                                                        "expression",
                                                        "T.X")))));
        store.importFiles(
                List.of(
                        new ImportFile(
                                BusinessLine.EAST,
                                "quoted.json",
                                json.writeValueAsString(document))),
                false);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.B")));
        store.publishCatalog(patch, store.previewCatalog(patch).previewToken());
        QueryProjectionFixture.prepare(source, store);
        var old = new LineageQueryServiceImpl(store);
        var database = database();
        equal(
                old.businessLineage(
                        ROOT,
                        "保函",
                        "upstream",
                        new LineageTraversalDO(4, 20, true, 20),
                        "mapped",
                        "proven"),
                database.businessLineage(
                        ROOT,
                        "保函",
                        "upstream",
                        new LineageTraversalDO(4, 20, true, 20),
                        "mapped",
                        "proven"));
        for (String view : List.of("raw", "mapped")) {
            equal(
                    old.businessLineage(
                            "column:S.QUOTED::X",
                            "O'Reilly_%!",
                            "both",
                            new LineageTraversalDO(3, 20, true, 20),
                            view,
                            "proven"),
                    database.businessLineage(
                            "column:S.QUOTED::X",
                            "O'Reilly_%!",
                            "both",
                            new LineageTraversalDO(3, 20, true, 20),
                            view,
                            "proven"));
            equal(
                    old.businessTags("_%!", 0, 10, "", view),
                    database.businessTags("_%!", 0, 10, "", view));
            equal(
                    old.businessBranches("table:S.A", "保函", 0, 10, view),
                    database.businessBranches("table:S.A", "保函", 0, 10, view));
        }
    }

    @Test
    public void testBusinessOnlySwitchKeepsLaterImportsAndCatalogPublicationsCurrent()
            throws Exception {
        QueryProjectionFixture.prepare(source, store);
        for (String name : List.of("mappedReadEnabled", "detailReadEnabled")) {
            var field = LineageServiceImpl.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(store, false);
        }
        var field = LineageServiceImpl.class.getDeclaredField("businessReadEnabled");
        field.setAccessible(true);
        field.set(store, true);
        var reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var current = new LineageQueryServiceImpl(store, reads, false, false, false, true);
        store.importFiles(
                List.of(
                        new ImportFile(
                                BusinessLine.EAST,
                                "added.json",
                                """
                {"schema_version":"1.0","dataset_id":"added","script_name":"added.sql","derivations":[
                  {"target":"S.ADDED::X","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],
                   "transform_logic":{"p":{"YWGSBM":"'新增标签'","expression":"T.X","sql_fragment":"SELECT T.X FROM S.ORG T"}}}]}
                """)),
                false);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.ADDED", "target", "S.BUS")));
        store.publishCatalog(patch, store.previewCatalog(patch).previewToken());
        var old = new LineageQueryServiceImpl(store);
        for (String view : List.of("raw", "mapped")) {
            equal(
                    old.businessTags("新增", 0, 10, "", view),
                    current.businessTags("新增", 0, 10, "", view));
            assertEquals(1, current.businessTags("新增", 0, 10, "", view).page().getTotalNum());
            equal(
                    old.businessBranches("table:S.ADDED", "新增标签", 0, 10, view),
                    current.businessBranches("table:S.ADDED", "新增标签", 0, 10, view));
            equal(
                    old.businessLineage(
                            ROOT,
                            "保函",
                            "both",
                            new LineageTraversalDO(4, 20, true, 20),
                            view,
                            "proven"),
                    current.businessLineage(
                            ROOT,
                            "保函",
                            "both",
                            new LineageTraversalDO(4, 20, true, 20),
                            view,
                            "proven"));
        }
    }
}
