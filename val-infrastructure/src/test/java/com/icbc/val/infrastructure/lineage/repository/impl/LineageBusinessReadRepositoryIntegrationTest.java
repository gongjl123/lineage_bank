package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;

public class LineageBusinessReadRepositoryIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private SQLiteDataSource source;
    private LineageRepositoryImpl repository;
    private LineageGraph raw;
    private MappedLineageGraph mapped;
    private static final String ROOT = "column:S.ORG::X";

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        repository = LineageLocalStorage.open(source, "sqlite", "");
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            for (String name :
                    List.of(
                            "映射查询投影V1.sql",
                            "查询投影V1升级V2.sql",
                            "查询投影V2升级V3.sql",
                            "查询明细索引精简.sql",
                            "查询投影V3升级V4.sql",
                            "查询投影V4升级V5.sql")) {
                for (String sql :
                        Files.readString(Path.of("..", "deploy", name))
                                .replace("lineage_", "")
                                .split(";")) {
                    if (!sql.isBlank()) {
                        s.execute(sql);
                    }
                }
            }
        }
        var converter =
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator());
        NormalizedDocument normalized;
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            normalized =
                    converter.parseAndNormalize(
                            new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                            "business.json",
                            BusinessLine.EAST);
        }
        var doc = normalized.document();
        var metadata = new LinkedHashMap<>(doc.metadata());
        metadata.put("business_line", "east");
        doc =
                new LineageDocumentDO(
                        doc.schemaVersion(),
                        doc.datasetId(),
                        doc.scriptName(),
                        doc.derivations(),
                        metadata);
        raw = new LineageGraph(List.of(doc), List.of(), new DruidValueLineageDecider());
        mapped = new MappedLineageGraph(raw, TableNameMapper.empty(), NameDictionary.empty());
        repository.replaceAll(
                List.of(
                        new LineageStoredDocumentDO(
                                doc.datasetId(),
                                "east",
                                "business.json",
                                "hash",
                                normalized.original(),
                                doc,
                                List.of(),
                                Instant.now())),
                raw);
        var lease = repository.acquireWrite("business-fixture", 120000);
        try {
            repository.publishQueryProjection(mapped, lease, repository.revision());
        } finally {
            repository.releaseWrite(lease);
        }
    }

    private LineageReadRepositoryImpl reader(int rows, long bytes) {
        return new LineageReadRepositoryImpl(
                source,
                LineageLocalMyBatis.sessions(source),
                new DataSourceTransactionManager(source),
                "sqlite",
                "",
                "",
                new LineageReadLimitsDO(rows, bytes, 30));
    }

    @Test
    public void testAdaptersShareBudgetLifecycleAndCompletePublishedProof() throws Exception {
        var escaped = new AtomicReference<LineageReadRepository.ReadSession>();
        for (String view : List.of("raw", "mapped")) {
            reader(10000, 16 * 1024 * 1024)
                    .read(
                            null,
                            s -> {
                                var context =
                                        new LineageBusinessQueryDO(
                                                view,
                                                ROOT,
                                                "保函",
                                                LineageBusinessQueryDO.Purpose.FIELD,
                                                "proven");
                                var business =
                                        ("mapped".equals(view) ? s.mapped() : s).business(context);
                                escaped.set(business);
                                assertEquals("proof", business.display(java.util.Map.of("marker", "proof"),
                                        com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog.disabled()).get("marker"));
                                assertEquals(s.revision(), business.revision());
                                assertEquals("applied", business.businessPlan().get("status"));
                                var graph =
                                        new LineageReadBusinessGraph(business, context)
                                                .field("upstream", 3, 20, true, 20);
                                assertEquals(4, ((List<?>) graph.get("nodes")).size());
                                var legacy =
                                        new LineageBusinessQueryDO(
                                                view,
                                                ROOT,
                                                "保函",
                                                LineageBusinessQueryDO.Purpose.FIELD,
                                                "legacy");
                                assertEquals(
                                        5,
                                        ((List<?>)
                                                        new LineageReadBusinessGraph(
                                                                        s.business(legacy), legacy)
                                                                .field("upstream", 3, 20, true, 20)
                                                                .get("nodes"))
                                                .size());
                                var both =
                                        business.neighbors(
                                                new LineageNeighborQueryDO(
                                                        List.of("column:S.ODS::X"),
                                                        "column",
                                                        "both",
                                                        true,
                                                        true,
                                                        0,
                                                        20));
                                assertFalse(
                                        both.items().stream()
                                                .anyMatch(
                                                        row ->
                                                                "column:S.B::X".equals(row.source())));
                                assertEquals(ROOT, business.resolve(ROOT));
                                assertTrue(business.relatedFieldCount("table:S.ORG") > 0);
                                assertFalse(
                                        business.projections(
                                                        new LineageProjectionQueryDO(
                                                                LineageProjectionQueryDO.Kind.NODE,
                                                                List.of(ROOT),
                                                                null,
                                                                null,
                                                                null,
                                                                0,
                                                                1))
                                                .items()
                                                .isEmpty());
                                assertEquals(s.revision(), business.mapped().revision());
                                var annotation =
                                        new LineageBusinessQueryDO(
                                                view,
                                                "table:S.ORG",
                                                "保函",
                                                LineageBusinessQueryDO.Purpose.ANNOTATION,
                                                "legacy");
                                var annotated = business.business(annotation);
                                var value =
                                        new LineageReadBusinessGraph(annotated, annotation)
                                                .annotate(
                                                        new LineageReadGraph(annotated, false)
                                                                .subgraph(
                                                                        "table:S.ORG",
                                                                        "both",
                                                                        3,
                                                                        20,
                                                                        true,
                                                                        20,
                                                                        null));
                                assertFalse(((List<?>) value.get("edges")).isEmpty());
                                var search =
                                        new LineageNodeSearchDO(
                                                "", "all", "", "", "all", "", "", "", "", "",
                                                List.of(), 0, 20);
                                assertTrue(annotated.search(search).total() > 0);
                                assertThrows(
                                        IllegalArgumentException.class,
                                        () ->
                                                annotated.search(
                                                        new LineageNodeSearchDO(
                                                                "", "table", "", "", "all", "", "",
                                                                "", "ORG", "", List.of(), 0, 20)));
                                var evidence =
                                        business.records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind.EVIDENCE,
                                                        view,
                                                        ROOT,
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        0,
                                                        10));
                                assertTrue(evidence.total() > 0);
                                var diagnostics =
                                        s.records(
                                                new LineageRecordQueryDO(
                                                        LineageRecordQueryDO.Kind
                                                                .BUSINESS_DIAGNOSTIC,
                                                        view,
                                                        ROOT,
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        "",
                                                        0,
                                                        10));
                                assertFalse(diagnostics.statusCounts().isEmpty());
                                String other = "raw".equals(view) ? "mapped" : "raw";
                                assertThrows(
                                        IllegalArgumentException.class,
                                        () ->
                                                annotated.records(
                                                        new LineageRecordQueryDO(
                                                                LineageRecordQueryDO.Kind.STATS,
                                                                other,
                                                                "",
                                                                "",
                                                                "",
                                                                "",
                                                                "",
                                                                "",
                                                                0,
                                                                1)));
                                assertThrows(
                                        IllegalStateException.class,
                                        () ->
                                                annotated.edgeMetadata(
                                                        "column", "missing", "missing"));
                                assertThrows(
                                        IllegalArgumentException.class,
                                        () ->
                                                s.business(
                                                        new LineageBusinessQueryDO(
                                                                view,
                                                                "missing",
                                                                "保函",
                                                                LineageBusinessQueryDO.Purpose
                                                                        .FIELD,
                                                                "proven")));
                                assertThrows(
                                        IllegalArgumentException.class,
                                        () ->
                                                s.business(
                                                        new LineageBusinessQueryDO(
                                                                view,
                                                                "table:S.ORG",
                                                                "保函",
                                                                LineageBusinessQueryDO.Purpose
                                                                        .FIELD,
                                                                "proven")));
                                return null;
                            });
        }
        assertThrows(IllegalStateException.class, () -> escaped.get().nodes(List.of(ROOT)));
        assertThrows(IllegalStateException.class, () -> escaped.get().businessSummary());
        assertThrows(IllegalStateException.class, () -> escaped.get().businessPlan());
        assertThrows(
                IllegalStateException.class,
                () -> escaped.get().edgeMetadata("column", ROOT, ROOT));
        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(1, 1024 * 1024)
                                .read(
                                        null,
                                        s ->
                                                s.business(
                                                        new LineageBusinessQueryDO(
                                                                "raw",
                                                                ROOT,
                                                                "保函",
                                                                LineageBusinessQueryDO.Purpose
                                                                        .FIELD,
                                                                "proven"))));
        assertThrows(
                LineageReadLimitException.class,
                () ->
                        reader(1000, 1)
                                .read(
                                        null,
                                        s ->
                                                s.business(
                                                        new LineageBusinessQueryDO(
                                                                "mapped",
                                                                ROOT,
                                                                "保函",
                                                                LineageBusinessQueryDO.Purpose
                                                                        .FIELD,
                                                                "proven"))));
    }

    @Test
    public void testBusinessRecordFailureRollsBackMarkerAndEarlierRows() throws Exception {
        var before = repository.revision();
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            // Force an insertion while retaining the old raw plan checked after rollback.
            s.executeUpdate(
                    "DELETE FROM query_records WHERE view_name='mapped' AND kind='BUSINESS_PLAN'");
            s.execute(
                    "CREATE TRIGGER fail_business BEFORE INSERT ON query_records WHEN NEW.kind='BUSINESS_PLAN' BEGIN SELECT RAISE(ABORT,'business failure'); END");
        }
        var lease = repository.acquireWrite("business-failure", 120000);
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            repository.applyChanges(
                                    List.of(),
                                    List.of(),
                                    raw,
                                    ignored -> {},
                                    lease,
                                    before,
                                    mapped));
        } finally {
            repository.releaseWrite(lease);
        }
        assertEquals(before, repository.revision());
        assertNull(repository.committedRevision("business-failure"));
        reader(1000, 1024 * 1024)
                .read(
                        before,
                        s ->
                                s.business(
                                                new LineageBusinessQueryDO(
                                                        "raw",
                                                        ROOT,
                                                        "保函",
                                                        LineageBusinessQueryDO.Purpose.FIELD,
                                                        "proven"))
                                        .businessPlan());
    }
}
