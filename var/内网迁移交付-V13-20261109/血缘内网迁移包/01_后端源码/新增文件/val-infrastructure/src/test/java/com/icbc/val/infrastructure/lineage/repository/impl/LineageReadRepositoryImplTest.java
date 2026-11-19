package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository.ReadSession;
import com.icbc.val.infrastructure.entity.*;
import com.icbc.val.infrastructure.mapper.*;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadRepositoryImplTest {
    @Mock private DataSource source;
    @Mock private SqlSessionTemplate sessions;
    @Mock private SqlSessionFactory factory;
    @Mock private PlatformTransactionManager transactions;
    @Mock private LineageReadMapper mapper;
    @Mock private LineageMappedReadMapper mapped;
    @Mock private LineageRecordReadMapper records;
    @Mock private LineageDocumentReadMapper documents;
    @Mock private LineageBusinessReadMapper business;
    private LineageReadRepositoryImpl repository;
    private final DatabaseRevision revision = new DatabaseRevision("source", 4, 2, 1, "published");
    private final String a = "table:S.A", b = "table:S.B";

    @Before
    public void setUp() {
        when(sessions.getSqlSessionFactory()).thenReturn(factory);
        when(factory.getConfiguration())
                .thenReturn(
                        new Configuration(
                                new Environment("test", new JdbcTransactionFactory(), source)));
        when(sessions.getMapper(LineageReadMapper.class)).thenReturn(mapper);
        when(sessions.getMapper(LineageMappedReadMapper.class)).thenReturn(mapped);
        when(sessions.getMapper(LineageRecordReadMapper.class)).thenReturn(records);
        when(sessions.getMapper(LineageDocumentReadMapper.class)).thenReturn(documents);
        when(sessions.getMapper(LineageBusinessReadMapper.class)).thenReturn(business);
        repository =
                new LineageReadRepositoryImpl(
                        source,
                        sessions,
                        transactions,
                        "gaussdb",
                        "host",
                        "lineage_",
                        new LineageReadLimitsDO(200, 65536, 7));
        lenient()
                .when(transactions.getTransaction(any()))
                .thenAnswer(call -> new SimpleTransactionStatus());
        lenient().when(mapper.revision(anyString())).thenReturn(revision);
        lenient().when(mapped.formatVersion(anyString())).thenReturn(5);
    }

    @Test
    public void testTransactionFixesRevisionAndExpiresSessionAfterCallback() {
        ReadSession escaped =
                repository.read(
                        revision,
                        session -> {
                            Assert.assertEquals(revision, session.revision());
                            return session;
                        });
        Assert.assertThrows(IllegalStateException.class, escaped::revision);
        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        Assert.assertTrue(definition.getValue().isReadOnly());
        Assert.assertEquals(
                TransactionDefinition.ISOLATION_REPEATABLE_READ,
                definition.getValue().getIsolationLevel());
        Assert.assertEquals(7, definition.getValue().getTimeout());
        verify(transactions).commit(any());
        Assert.assertThrows(
                LineageReadVersionException.class,
                () ->
                        repository.read(
                                new DatabaseRevision("other", 1, 1, 1, ""), ReadSession::revision));
        verify(transactions).rollback(any());
        Assert.assertEquals(
                revision,
                repository.readForPreparation(
                        revision, LineagePublicationLimitsDO.defaults(), ReadSession::revision));
        verifyZeroInteractions(source);
    }

    @Test
    public void testRawNodesSearchRelationsAndMetricsUseHostSchema() {
        rawNode();
        when(mapper.nodeSearchCount(anyString(), any(), eq(false), anyString(), eq("")))
                .thenReturn(1L);
        when(mapper.nodeSearchSizes(anyString(), any(), eq(false), anyString(), eq("")))
                .thenReturn(List.of(size(a)));
        when(mapper.relatedFieldCount(anyString(), anyString(), eq(a))).thenReturn(3L);
        when(mapper.neighborCount(anyString(), anyString(), any(), eq(false))).thenReturn(1L);
        when(mapper.neighbors(anyString(), anyString(), any(), eq(false)))
                .thenReturn(List.of(new LineageNeighborEntity(a, b, 2)));
        repository.read(
                revision,
                session -> {
                    var node = session.nodes(List.of(a)).get(0);
                    Assert.assertEquals(3L, node.detail().get("field_count"));
                    Assert.assertEquals(1L, node.detail().get("upstream_count"));
                    Assert.assertEquals(a, session.search(search("")).items().get(0).id());
                    Assert.assertEquals(3, session.relatedFieldCount(a));
                    Assert.assertEquals(
                            2, session.neighbors(neighbors()).items().get(0).evidenceCount());
                    return null;
                });
        verify(mapper, atLeastOnce())
                .projectionDetails(eq("\"host\".\"lineage_entities\""), eq(List.of(a)));
        verify(mapper)
                .neighbors(
                        eq("\"host\".\"lineage_entities\""),
                        eq("\"host\".\"lineage_relations\""),
                        any(),
                        eq(false));
    }

    @Test
    public void testDocumentReadsSeparateManifestFromContentAndPreserveFingerprint()
            throws Exception {
        var query = new LineageDocumentQueryDO("", "FSIS", "", 0, 20);
        var normalized =
                new ObjectMapper()
                        .writeValueAsBytes(
                                new LineageDocumentDO(
                                        "1.0",
                                        "doc",
                                        "a.sql",
                                        List.of(),
                                        Map.of("application", "FSIS", "import_schema", "YBT")));
        when(documents.count(anyString(), anyString(), eq(query), eq(false))).thenReturn(1L);
        when(documents.allCount(anyString())).thenReturn(2L);
        when(documents.sizes(anyString(), anyString(), eq(query), eq(false)))
                .thenReturn(List.of(size("doc")));
        when(documents.manifests(anyString(), anyString(), eq(List.of("doc")), eq(false)))
                .thenReturn(
                        List.of(
                                new LineageDocumentManifestEntity(
                                        "doc",
                                        "EAST",
                                        "a.json",
                                        "hash",
                                        Timestamp.from(Instant.EPOCH),
                                        "FSIS",
                                        "YBT",
                                        "a.sql",
                                        0,
                                        0)));
        when(documents.contentSize(anyString(), anyString(), eq("doc"), anyBoolean(), eq(false)))
                .thenReturn(size("doc"));
        when(documents.content(anyString(), anyString(), eq("doc"), anyBoolean()))
                .thenReturn(
                        new LineageDocumentContentEntity(
                                "doc", "EAST", "a.json", "hash", null, normalized, "[]"));
        when(documents.legacyCount(anyString(), anyString(), eq(false))).thenReturn(1L);
        when(documents.storedSizes(anyString(), anyString(), eq(List.of("doc")), eq(false)))
                .thenReturn(List.of(size("doc")));
        when(documents.storedRows(anyString(), anyString(), eq(List.of("doc"))))
                .thenReturn(
                        List.of(
                                new LineageStoredDocumentEntity(
                                        "doc",
                                        "EAST",
                                        "a.json",
                                        "hash",
                                        null,
                                        new byte[] {'{', '}'},
                                        normalized,
                                        "[]")));
        when(documents.matchSizes(anyString(), anyString(), any(), eq(false)))
                .thenReturn(List.of(size("doc")));
        when(documents.hashTotals(anyString())).thenReturn(new LineageReadTotalsEntity(1, 10));
        when(documents.hashes(anyString(), anyInt()))
                .thenReturn(List.of(new LineageDocumentHashEntity("doc", "hash")));
        repository.read(
                revision,
                session -> {
                    var page = session.documents(query);
                    Assert.assertEquals(1, page.total());
                    Assert.assertEquals(2, page.allTotal());
                    Assert.assertEquals("FSIS", page.items().get(0).detail().get("application"));
                    Assert.assertEquals(
                            "doc", session.document("doc", true).detail().get("dataset_id"));
                    Assert.assertTrue(
                            session.document("doc", false).detail().containsKey("manifest"));
                    Assert.assertEquals(1, session.legacyDocumentCount());
                    Assert.assertEquals(
                            "a.sql",
                            session.storedDocuments(List.of("doc"))
                                    .get(0)
                                    .normalized()
                                    .scriptName());
                    Assert.assertEquals(
                            "doc",
                            session.documentMatches(
                                            new LineageDocumentMatchDO(
                                                    LineageDocumentMatchDO.Kind.NAME,
                                                    "EAST",
                                                    "a.json",
                                                    "a.sql",
                                                    "doc"))
                                    .get(0)
                                    .id());
                    Assert.assertEquals(64, session.documentFingerprint("").length());
                    return null;
                });
        verify(documents)
                .content(
                        eq("\"host\".\"lineage_documents\""),
                        eq("\"host\".\"lineage_payloads\""),
                        eq("doc"),
                        eq(true));
    }

    @Test
    public void testMappedViewResolvesAliasesAndReturnsPublishedEdgeMetadata() {
        when(mapped.resolve(anyString(), eq("table:OLD.A"))).thenReturn(a);
        when(mapper.projectionCount(anyString(), any())).thenReturn(1L);
        when(mapper.projectionSizes(anyString(), any(), eq(false))).thenReturn(List.of(size(a)));
        when(mapper.projectionDetails(anyString(), eq(List.of(a)))).thenReturn(List.of(node()));
        when(mapped.searchCount(anyString(), any(), eq(false), anyString(), eq(""))).thenReturn(1L);
        when(mapped.searchSizes(anyString(), any(), eq(false), anyString(), eq("")))
                .thenReturn(List.of(size(a)));
        when(mapped.assetCount(
                        anyString(), anyString(), anyString(), any(), anyString(), eq(false)))
                .thenReturn(1L);
        when(mapped.assetSizes(
                        anyString(), anyString(), anyString(), any(), anyString(), eq(false)))
                .thenReturn(List.of(size(a)));
        when(mapper.relatedFieldCount(anyString(), anyString(), eq(a))).thenReturn(3L);
        when(mapped.neighborCount(anyString(), any())).thenReturn(1L);
        when(mapped.neighborSizes(anyString(), any(), eq(false))).thenReturn(List.of(size("edge")));
        when(mapper.projectionDetails(anyString(), eq(List.of("edge"))))
                .thenReturn(
                        List.of(
                                new LineageProjectionEntity(
                                        "edge",
                                        "{\"source\":\"table:S.A\",\"target\":\"table:S.B\",\"evidence_count\":2,\"mapping_evidence_count\":1,\"business_lines\":[\"EAST\"]}",
                                        100)));
        repository.read(
                revision,
                session -> {
                    var view = session.mapped();
                    Assert.assertSame(view, view.mapped());
                    Assert.assertEquals(revision, view.revision());
                    Assert.assertEquals(a, view.resolve("table:OLD.A"));
                    Assert.assertEquals(a, view.resolve("table:OLD.A"));
                    Assert.assertEquals(a, view.nodes(List.of(a)).get(0).id());
                    Assert.assertEquals(1, view.search(search("")).total());
                    Assert.assertEquals(1, view.search(search("A")).total());
                    Assert.assertEquals(3, view.relatedFieldCount(a));
                    Assert.assertEquals(
                            2, view.neighbors(neighbors()).items().get(0).evidenceCount());
                    Assert.assertEquals(
                            List.of("EAST"),
                            view.edgeMetadata("table", a, b).get("business_lines"));
                    return null;
                });
        verify(mapped).resolve(anyString(), eq("table:OLD.A"));
    }

    @Test
    public void testReadBudgetIsCheckedBeforeLargePayloadAndProjectionMustMatchRevision() {
        when(mapper.projectionSizes(anyString(), any(), eq(false)))
                .thenReturn(List.of(new LineageProjectionEntity(a, null, 65537)));
        Assert.assertThrows(
                LineageReadLimitException.class,
                () -> repository.read(revision, session -> session.projections(projection())));
        verify(mapper, never()).projectionDetails(anyString(), anyList());
        when(mapped.formatVersion(anyString())).thenReturn(3);
        Assert.assertThrows(
                LineageReadProjectionException.class,
                () -> repository.read(revision, ReadSession::mapped));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LineageReadRepositoryImpl(
                                source,
                                sessions,
                                transactions,
                                "gaussdb",
                                "host;drop",
                                "lineage_",
                                new LineageReadLimitsDO(200, 1024, 7)));
    }

    @Test
    public void testBusinessAnnotationPreservesMetricsAndUsesEvidenceScope() {
        rawNode();
        recordRows("{\"tag\":\"业务\"}");
        when(business.nodeSizes(anyString(), any(), anyList(), eq(false)))
                .thenReturn(List.of(size("metric")));
        when(mapper.projectionDetails(anyString(), eq(List.of("metric"))))
                .thenReturn(
                        List.of(
                                new LineageProjectionEntity(
                                        "metric",
                                        "{\"id\":\"table:S.A\",\"business_match\":true,\"business_field_count\":2}",
                                        100)));
        when(business.count(anyString(), any(), any(), anyList(), eq(false))).thenReturn(1L);
        when(business.edges(anyString(), any(), any(), anyList(), eq(false)))
                .thenReturn(
                        List.of(new LineageBusinessEdgeEntity(a, b, 5, 3, 2, 1, 0, 0, false, 10)));
        when(records.statusCounts(anyString(), any()))
                .thenReturn(
                        List.of(
                                new LineageCodeCountEntity("matched", 3),
                                new LineageCodeCountEntity(null, 1)));
        var context =
                new LineageBusinessQueryDO(
                        "raw", a, "业务", LineageBusinessQueryDO.Purpose.ANNOTATION, "legacy");
        repository.read(
                revision,
                session -> {
                    var view = session.business(context);
                    Assert.assertEquals(revision, view.revision());
                    Assert.assertEquals(a, view.resolve(a));
                    Assert.assertEquals("业务", view.businessSummary().get("tag"));
                    Assert.assertTrue(view.businessPlan().isEmpty());
                    Assert.assertEquals(
                            true, view.nodes(List.of(a)).get(0).detail().get("business_match"));
                    Assert.assertEquals(1, view.projections(projection()).total());
                    Assert.assertEquals(0, view.relatedFieldCount(a));
                    Assert.assertEquals(0, view.search(search("")).total());
                    Assert.assertEquals(
                            5, view.neighbors(neighbors()).items().get(0).evidenceCount());
                    Assert.assertEquals(
                            3L, view.edgeMetadata("table", a, b).get("business_match_count"));
                    Assert.assertEquals(
                            1,
                            view.records(recordQuery(LineageRecordQueryDO.Kind.EVIDENCE, "raw", a))
                                    .total());
                    Assert.assertEquals(
                            3L,
                            session.records(
                                            recordQuery(
                                                    LineageRecordQueryDO.Kind.BUSINESS_DIAGNOSTIC,
                                                    "raw",
                                                    a))
                                    .statusCounts()
                                    .get("matched")
                                    .longValue());
                    Assert.assertEquals(
                            1L,
                            session.records(
                                            recordQuery(
                                                    LineageRecordQueryDO.Kind.BUSINESS_DIAGNOSTIC,
                                                    "raw",
                                                    a))
                                    .statusCounts()
                                    .get("")
                                    .longValue());
                    Assert.assertEquals(revision, view.mapped().revision());
                    Assert.assertEquals(revision, view.business(context).revision());
                    return null;
                });
        verify(records)
                .metrics(
                        anyString(),
                        argThat(q -> q.kind() == LineageRecordQueryDO.Kind.EVIDENCE),
                        eq(context),
                        eq("DIRECT"));
    }

    @Test
    public void testMappedBusinessFieldUsesProofCountsAndDistinctBusinessLines() {
        String column = "column:S.B::X";
        when(mapped.resolve(anyString(), eq(column))).thenReturn(column);
        when(mapper.projectionCount(anyString(), any())).thenReturn(1L);
        when(mapper.projectionSizes(anyString(), any(), eq(false)))
                .thenReturn(List.of(size(column)));
        when(mapper.projectionDetails(anyString(), eq(List.of(column))))
                .thenReturn(
                        List.of(
                                new LineageProjectionEntity(
                                        column,
                                        "{\"id\":\"column:S.B::X\",\"type\":\"column\"}",
                                        50)));
        recordRows("{\"status\":\"applied\",\"constrained_targets\":[\"column:S.B::X\"]}");
        when(business.count(anyString(), any(), any(), anyList(), eq(false))).thenReturn(1L);
        when(business.edges(anyString(), any(), any(), anyList(), eq(false)))
                .thenReturn(
                        List.of(
                                new LineageBusinessEdgeEntity(
                                        "column:S.A::X", column, 5, 4, 3, 2, 4, 1, true, 10)));
        when(business.lines(anyString(), any(), any(), anyList(), anyList(), eq(false)))
                .thenReturn(
                        List.of(
                                new LineageEdgeLinesEntity(
                                        "column:S.A::X",
                                        column,
                                        "[\"YBT\",\"EAST\",\"YBT\",\"\"]")));
        var context =
                new LineageBusinessQueryDO(
                        "mapped", column, "业务", LineageBusinessQueryDO.Purpose.FIELD, "proven");
        repository.read(
                revision,
                session -> {
                    var mappedView = session.mapped();
                    Assert.assertEquals(
                            1,
                            mappedView
                                    .records(
                                            recordQuery(
                                                    LineageRecordQueryDO.Kind.EVIDENCE,
                                                    "mapped",
                                                    column))
                                    .total());
                    var view = mappedView.business(context);
                    Assert.assertEquals("applied", view.businessPlan().get("status"));
                    Assert.assertEquals(
                            true,
                            view.nodes(List.of(column)).get(0).detail().get("business_match"));
                    var query =
                            new LineageNeighborQueryDO(
                                    List.of(column), "column", "upstream", true, true, 0, 20);
                    Assert.assertEquals(5, view.neighbors(query).items().get(0).evidenceCount());
                    var metadata = view.edgeMetadata("column", "column:S.A::X", column);
                    Assert.assertEquals(2L, metadata.get("business_direct_count"));
                    Assert.assertEquals(1L, metadata.get("mapping_evidence_count"));
                    Assert.assertEquals(List.of("EAST", "YBT"), metadata.get("business_lines"));
                    return null;
                });
        when(business.edges(anyString(), any(), any(), anyList(), eq(false)))
                .thenReturn(
                        List.of(
                                new LineageBusinessEdgeEntity(
                                        "column:S.A::X", column, 5, 4, 3, 2, 4, 1, false, 10)));
        repository.read(
                revision,
                session -> {
                    var view = session.business(context);
                    view.neighbors(
                            new LineageNeighborQueryDO(
                                    List.of(column), "column", "upstream", true, true, 0, 20));
                    var metadata = view.edgeMetadata("column", "column:S.A::X", column);
                    Assert.assertEquals(3L, metadata.get("business_direct_count"));
                    Assert.assertEquals(4L, metadata.get("mapping_evidence_count"));
                    return null;
                });
    }

    private void recordRows(String detail) {
        when(records.metrics(anyString(), any(), any(), anyString()))
                .thenReturn(new LineageRecordMetricsEntity(1, 2, 1, 1, 0));
        when(records.sizes(
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        eq(false),
                        any(),
                        anyString()))
                .thenReturn(List.of(size("record")));
        when(records.details(anyString(), anyString(), eq(List.of("record"))))
                .thenReturn(List.of(new LineageQueryDetailEntity("record", detail, null, null)));
    }

    private LineageRecordQueryDO recordQuery(
            LineageRecordQueryDO.Kind kind, String view, String root) {
        return new LineageRecordQueryDO(kind, view, root, "", "", "", "", "", 0, 20);
    }

    private void rawNode() {
        when(mapper.projectionCount(anyString(), any())).thenReturn(1L);
        when(mapper.projectionSizes(anyString(), any(), eq(false))).thenReturn(List.of(size(a)));
        when(mapper.projectionDetails(anyString(), anyList())).thenReturn(List.of(node()));
        when(mapper.nodeMetrics(anyString(), anyString(), anyString(), any(), eq(false)))
                .thenReturn(List.of(new LineageNodeMetricsEntity(a, 1, 2, 3, 0, false)));
    }

    private LineageProjectionEntity node() {
        return new LineageProjectionEntity(a, "{\"id\":\"table:S.A\",\"type\":\"table\"}", 50);
    }

    private LineageProjectionEntity size(String id) {
        return new LineageProjectionEntity(id, null, 100);
    }

    private LineageProjectionQueryDO projection() {
        return new LineageProjectionQueryDO(
                LineageProjectionQueryDO.Kind.NODE, List.of(a), null, null, null, 0, 20);
    }

    private LineageNeighborQueryDO neighbors() {
        return new LineageNeighborQueryDO(List.of(a), "table", "both", true, true, 0, 20);
    }

    private LineageNodeSearchDO search(String name) {
        return new LineageNodeSearchDO(
                "", "table", "", "", "all", "", "", "", name, "", List.of(), 0, 20);
    }
}
