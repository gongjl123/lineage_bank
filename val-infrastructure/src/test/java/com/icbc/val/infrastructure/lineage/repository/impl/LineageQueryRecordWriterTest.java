package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.infrastructure.entity.LineageImportRecordEntity;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.sql.*;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryRecordWriterTest {
    @Mock private Connection connection;
    @Mock private PreparedStatement inserts;
    @Mock private PreparedStatement contents;
    @Mock private PreparedStatement seen;
    @Mock private Statement cleanup;
    @Mock private LineageImportMapper mapper;
    private final ObjectMapper json = new ObjectMapper();
    private final MappedLineageGraph graph =
            StorageGraphFixture.mapped(StorageGraphFixture.document("a", "S.A", "hash", true));

    @Before
    public void setUp() throws Exception {
        when(connection.prepareStatement(startsWith("INSERT INTO records("))).thenReturn(inserts);
        when(connection.prepareStatement(startsWith("INSERT INTO contents("))).thenReturn(contents);
        lenient()
                .when(
                        connection.prepareStatement(
                                startsWith("INSERT INTO lineage_publication_record_ids(")))
                .thenReturn(seen);
        lenient()
                .when(connection.prepareStatement(startsWith("INSERT INTO orders(")))
                .thenReturn(seen);
        lenient().when(connection.createStatement()).thenReturn(cleanup);
    }

    @Test
    public void testInitialWriteSharesLargeContentAndSkipsOldRecordComparison() throws Exception {
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", true)
                .write(graph, () -> {});
        verify(mapper, never()).selectQueryRecords(anyString(), anyList(), anyBoolean());
        verify(mapper, atLeastOnce()).selectContentIds(eq("contents"), anyList());
        verify(contents, atLeastOnce()).addBatch();
        verify(inserts, atLeastOnce()).addBatch();
        verify(mapper).clearProjection("contents");
        verify(mapper, never()).deleteUnusedContents("contents", "records");
        verify(connection, never()).createStatement();
        verify(connection, never()).commit();
    }

    @Test
    public void testUnchangedRecordsOnlyMarkIdsAndReuseSharedContent() throws Exception {
        when(mapper.hasQueryRecords("records")).thenReturn(true);
        var previous = previous(false);
        when(mapper.selectQueryRecords(eq("records"), anyList(), eq(false)))
                .thenAnswer(call -> select(previous, call.getArgument(1)));
        when(mapper.selectContentIds(eq("contents"), anyList()))
                .thenAnswer(call -> call.getArgument(1));
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", false)
                .write(graph, () -> {});
        verify(inserts, never()).addBatch();
        verify(contents, never()).addBatch();
        verify(seen, times(previous.size())).addBatch();
        verify(mapper, never()).deleteQueryRecords(anyString(), anyList());
        verify(cleanup).executeUpdate(startsWith("DELETE FROM records WHERE NOT EXISTS"));
        verify(cleanup).executeUpdate("DROP TABLE lineage_publication_record_ids");
        verify(mapper).deleteUnusedContents("contents", "records");
        verify(mapper, never()).clearProjection("contents");
    }

    @Test
    public void testIncrementalWriteInsertsOnlyMissingRecordWithOriginalDetail() throws Exception {
        when(mapper.hasQueryRecords("records")).thenReturn(true);
        var previous = previous(false);
        var missing = previous.remove(0);
        when(mapper.selectQueryRecords(eq("records"), anyList(), eq(false)))
                .thenAnswer(call -> select(previous, call.getArgument(1)));
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", false)
                .write(graph, () -> {});
        verify(inserts).setString(1, missing.id());
        verify(inserts).setString(12, missing.detail());
        verify(inserts).addBatch();
        verify(seen, times(previous.size() + 1)).addBatch();
        verify(mapper, never()).deleteQueryRecords(anyString(), anyList());
    }

    @Test
    public void testChangedRecordsReplaceOnlyChangedIdUsingServerDigests() throws Exception {
        when(mapper.hasQueryRecords("records")).thenReturn(true);
        var previous = previous(true);
        var old = previous.get(0);
        previous.set(
                0,
                new LineageImportRecordEntity(
                        old.id(),
                        old.viewName(),
                        old.kind(),
                        old.ordinal(),
                        old.source(),
                        old.target(),
                        old.sourceParent(),
                        old.targetParent(),
                        old.code(),
                        old.severity(),
                        old.searchText(),
                        "changed-digest",
                        old.contentId()));
        when(mapper.selectQueryRecords(eq("records"), anyList(), eq(true)))
                .thenAnswer(call -> select(previous, call.getArgument(1)));
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", true)
                .write(graph, () -> {});
        verify(mapper).deleteQueryRecords("records", List.of(old.id()));
        verify(inserts).addBatch();
        verify(connection, never()).commit();
    }

    @Test
    public void testReorderedRecordsUpdateOnlyOrderWithoutReplacingPayloads() throws Exception {
        when(mapper.hasQueryRecords("records")).thenReturn(true);
        var previous = previous(true);
        var old = previous.get(0);
        previous.set(
                0,
                new LineageImportRecordEntity(
                        old.id(),
                        old.viewName(),
                        old.kind(),
                        old.ordinal() + 1,
                        old.source(),
                        old.target(),
                        old.sourceParent(),
                        old.targetParent(),
                        old.code(),
                        old.severity(),
                        old.searchText(),
                        old.detail(),
                        old.contentId()));
        when(mapper.selectQueryRecords(eq("records"), anyList(), eq(true)))
                .thenAnswer(call -> select(previous, call.getArgument(1)));
        when(mapper.selectContentIds(eq("contents"), anyList()))
                .thenAnswer(call -> call.getArgument(1));
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", true)
                .write(graph, () -> {});
        verify(inserts, never()).addBatch();
        verify(contents, never()).addBatch();
        verify(mapper, never()).deleteQueryRecords(anyString(), anyList());
        verify(cleanup).executeUpdate(startsWith("UPDATE orders AS r SET ordinal="));
        verify(connection, never()).commit();
    }

    @Test
    public void testNullOptionalColumnsDoNotRewriteUnchangedRecordsWithServerDigests()
            throws Exception {
        when(mapper.hasQueryRecords("records")).thenReturn(true);
        var previous =
                previous(true).stream()
                        .map(
                                row ->
                                        new LineageImportRecordEntity(
                                                row.id(),
                                                row.viewName(),
                                                row.kind(),
                                                row.ordinal(),
                                                emptyToNull(row.source()),
                                                emptyToNull(row.target()),
                                                emptyToNull(row.sourceParent()),
                                                emptyToNull(row.targetParent()),
                                                emptyToNull(row.code()),
                                                emptyToNull(row.severity()),
                                                row.searchText(),
                                                row.detail(),
                                                row.contentId()))
                        .toList();
        Assert.assertTrue(
                previous.stream().anyMatch(row -> row.code() == null && row.searchText() == null));
        when(mapper.selectQueryRecords(eq("records"), anyList(), eq(true)))
                .thenAnswer(call -> select(previous, call.getArgument(1)));
        when(mapper.selectContentIds(eq("contents"), anyList()))
                .thenAnswer(call -> call.getArgument(1));
        new LineageQueryRecordWriter(
                        connection, mapper, json, "records", "contents", "orders", true)
                .write(graph, () -> {});
        verify(inserts, never()).addBatch();
        verify(mapper, never()).deleteQueryRecords(anyString(), anyList());
        verify(seen, times(previous.size())).addBatch();
    }

    private List<LineageImportRecordEntity> previous(boolean digest) throws Exception {
        var codec = new LineageQueryContentCodec(json);
        var result = new ArrayList<LineageImportRecordEntity>();
        try (var rows = graph.streamQueryRecords()) {
            for (var row : rows.toList()) {
                var split = codec.split(row);
                result.add(
                        new LineageImportRecordEntity(
                                row.id(),
                                row.view(),
                                row.kind().name(),
                                Math.toIntExact(row.ordinal()),
                                row.source(),
                                row.target(),
                                row.sourceParent(),
                                row.targetParent(),
                                row.code(),
                                row.severity(),
                                digest ? md5(emptyToNull(row.searchText())) : row.searchText(),
                                digest ? md5(split.detail()) : split.detail(),
                                split.id()));
            }
        }
        return result;
    }

    private List<LineageImportRecordEntity> select(
            List<LineageImportRecordEntity> rows, List<String> ids) {
        return rows.stream().filter(row -> ids.contains(row.id())).toList();
    }

    private String md5(String value) throws Exception {
        return value == null
                ? null
                : HexFormat.of()
                        .formatHex(
                                java.security.MessageDigest.getInstance("MD5")
                                        .digest(
                                                value.getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8)));
    }

    private String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
