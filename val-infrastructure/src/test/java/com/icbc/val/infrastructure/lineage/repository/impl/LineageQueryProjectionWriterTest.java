package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import java.sql.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryProjectionWriterTest {
    @Mock private Connection connection;
    @Mock private PreparedStatement rows;
    @Mock private PreparedStatement version;
    @Mock private LineageImportMapper mapper;
    private LineageQueryProjectionWriter writer;
    private final DatabaseRevision revision = new DatabaseRevision("source", 4, 3, 2, "operation");

    @Before
    public void setUp() throws Exception {
        when(connection.prepareStatement(anyString())).thenReturn(rows);
        lenient()
                .when(connection.prepareStatement(startsWith("INSERT INTO query_state")))
                .thenReturn(version);
        writer =
                new LineageQueryProjectionWriter(
                        connection, mapper, new ObjectMapper(), name -> name, true);
    }

    @Test
    public void testPublicationWritesVersionOnlyAfterAllProjectionBatches() throws Exception {
        writer.write(
                StorageGraphFixture.mapped(StorageGraphFixture.document("a", "S.A", "hash", false)),
                revision);
        var order = inOrder(rows, version);
        order.verify(rows, atLeastOnce()).executeBatch();
        order.verify(version).setString(1, "source");
        order.verify(version).setLong(2, 4);
        order.verify(version).setLong(3, 3);
        order.verify(version).setLong(4, 2);
        order.verify(version).setString(5, "operation");
        order.verify(version).executeUpdate();
        verify(mapper).clearProjection("query_nodes");
        verify(mapper).clearProjection("query_aliases");
        verify(connection, never()).commit();
    }

    @Test
    public void testFailedBatchDoesNotWritePublicationMarkerOrCommit() throws Exception {
        doThrow(new SQLException("batch failure")).when(rows).executeBatch();
        Assert.assertThrows(
                SQLException.class,
                () -> writer.write(StorageGraphFixture.mapped(), revision, () -> {}));
        verifyZeroInteractions(version);
        verify(connection, never()).commit();
        verify(rows, atLeastOnce()).close();
    }
}
