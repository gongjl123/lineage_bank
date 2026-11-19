package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.infrastructure.entity.*;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import org.apache.ibatis.executor.result.DefaultResultContext;
import org.apache.ibatis.session.ResultHandler;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.sql.*;
import java.util.*;
import java.util.stream.Stream;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class IncrementalProjectionWriterTest {
    @Mock private Connection connection;
    @Mock private PreparedStatement batch;
    @Mock private LineageImportMapper mapper;
    private final ObjectMapper json = new ObjectMapper();

    @Before
    public void setUp() throws Exception {
        when(connection.prepareStatement(anyString())).thenReturn(batch);
    }

    @Test
    public void testInitialWriteBatchesDocumentsBeforeRelationsAndReportsActualRows()
            throws Exception {
        var document = StorageGraphFixture.document("doc", "S.A", "new", false);
        var issue =
                LineageIssue.of(
                        "WARNING", "message", "doc", "S.B::X", LineageIssue.Severity.WARNING);
        var graph =
                new LineageGraph(List.of(document.normalized()), List.of(issue), relation -> true);
        var progress = new ArrayList<ImportProgress>();
        long written =
                new IncrementalProjectionWriter(
                                connection, mapper, json, name -> name, true, progress::add)
                        .write(List.of(document), List.of(), graph);
        Assert.assertTrue(written > 3);
        Assert.assertEquals(written, progress.get(progress.size() - 1).completed());
        Assert.assertEquals(written, progress.get(progress.size() - 1).total());
        var sql = ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sql.capture());
        var statements = sql.getAllValues();
        Assert.assertTrue(
                statements.indexOf("INSERT INTO payloads (key,data) VALUES (?,?)")
                        < statements.indexOf(
                                "INSERT INTO relations (id,document_id,derivation_id,source,target,source_ordinal,path,business_tag,detail) VALUES (?,?,?,?,?,?,?,?,?)"));
        verify(batch, times(Math.toIntExact(written))).addBatch();
        verify(connection, never()).commit();
    }

    @Test
    public void testIncrementalWriteComparesStoredJsonAndRemovesOldPayloadKeys() throws Exception {
        var before = StorageGraphFixture.document("doc", "S.A", "old", false);
        var after = StorageGraphFixture.document("doc", "S.C", "new", false);
        var original = StorageGraphFixture.graph(before);
        Map<String, List<LineageImportDetailEntity>> persisted = new HashMap<>();
        persisted.put("entities", details(original.streamEntityRecordsForStorage()));
        persisted.put("derivations", details(original.streamDerivationRecordsForStorage()));
        persisted.put("relations", details(original.streamRelationRecordsForStorage()));
        doAnswer(
                        call -> {
                            feed(
                                    call.getArgument(1),
                                    List.of(
                                            new LineageImportDocumentEntity(
                                                    "doc",
                                                    "original:doc:old",
                                                    "normalized:doc:old"),
                                            new LineageImportDocumentEntity(
                                                    "removed",
                                                    "original:removed:old",
                                                    "normalized:removed:old")));
                            return null;
                        })
                .when(mapper)
                .selectDocumentKeys(eq("documents"), any());
        doAnswer(
                        call -> {
                            feed(call.getArgument(2), persisted.get(call.getArgument(0)));
                            return null;
                        })
                .when(mapper)
                .selectProjectionSignatures(anyString(), eq(false), any());
        when(mapper.selectProjectionDetails(anyString(), anyList()))
                .thenAnswer(
                        call -> {
                            List<String> ids = call.getArgument(1);
                            return persisted.get(call.getArgument(0)).stream()
                                    .filter(row -> ids.contains(row.id()))
                                    .toList();
                        });
        doAnswer(
                        call -> {
                            feed(
                                    call.getArgument(1),
                                    List.of(
                                            new LineageImportIssueEntity(
                                                    "old-issue",
                                                    "OLD",
                                                    "warning",
                                                    "doc",
                                                    "",
                                                    "old",
                                                    "{}")));
                            return null;
                        })
                .when(mapper)
                .selectIssues(eq("issues"), any());
        long written =
                new IncrementalProjectionWriter(
                                connection, mapper, json, name -> name, false, ignored -> {})
                        .write(
                                List.of(after),
                                List.of("removed"),
                                StorageGraphFixture.graph(after));
        Assert.assertTrue(written > 3);
        verify(batch).setString(1, "original:doc:old");
        verify(batch).setString(1, "normalized:removed:old");
        verify(batch).setString(1, "old-issue");
        verify(mapper, atLeastOnce()).selectProjectionDetails(anyString(), anyList());
        verify(connection, never()).commit();
    }

    @Test
    public void testEmptyIssueLocationMatchesPersistedNullWithoutWritingAgain() throws Exception {
        var issue = LineageIssue.of("TEST", "notice", "", "", LineageIssue.Severity.WARNING);
        doAnswer(
                        call -> {
                            feed(
                                    call.getArgument(1),
                                    List.of(
                                            new LineageImportIssueEntity(
                                                    "existing",
                                                    "TEST",
                                                    "warning",
                                                    null,
                                                    null,
                                                    "notice",
                                                    "{}")));
                            return null;
                        })
                .when(mapper)
                .selectIssues(eq("issues"), any());
        var graph = new LineageGraph(List.of(), List.of(issue), relation -> true);
        long written =
                new IncrementalProjectionWriter(
                                connection, mapper, json, name -> name, true, ignored -> {})
                        .write(List.of(), List.of(), graph);
        Assert.assertEquals(0, written);
        verify(batch, never()).addBatch();
    }

    private List<LineageImportDetailEntity> details(Stream<Map<String, Object>> stream)
            throws Exception {
        var result = new ArrayList<LineageImportDetailEntity>();
        try (stream) {
            for (var row : stream.toList()) {
                result.add(
                        new LineageImportDetailEntity(
                                (String) row.get("id"),
                                json.writerWithDefaultPrettyPrinter().writeValueAsString(row)));
            }
        }
        return result;
    }

    private <T> void feed(ResultHandler<T> handler, List<T> rows) {
        var context = new DefaultResultContext<T>();
        for (T row : rows) {
            context.nextResultObject(row);
            handler.handleResult(context);
        }
    }
}
