package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;
import org.mockito.Mock;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class BoundedJdbcBatchTest {
    @Mock
    private PreparedStatement statement;
    @Mock
    private PreparedStatement parent;
    @Mock
    private PreparedStatement child;

    @Test
    public void testBounds_RowsAndReleasesParametersWithoutCommitting() throws Exception {
        try (BoundedJdbcBatch batch = new BoundedJdbcBatch(statement)) {
            for (int index = 0; index < BoundedJdbcBatch.MAX_ROWS + 1; index++) {
                batch.add("row", index);
            }
            verify(statement).executeBatch();
            batch.flush();
            batch.flush();
            verify(statement, times(2)).executeBatch();
            verify(statement, times(2)).clearBatch();
            verify(statement, times(2)).clearParameters();
        }
        verify(statement).close();
    }

    @Test
    public void testFlushes_BeforeByteLimitAndIsolatesOversizedValues() throws Exception {
        byte[] half = new byte[(int) BoundedJdbcBatch.MAX_BYTES / 2];
        byte[] oversized = new byte[(int) BoundedJdbcBatch.MAX_BYTES + 1];
        try (BoundedJdbcBatch batch = new BoundedJdbcBatch(statement)) {
            batch.add("a", half);
            batch.add("b", half);
            verify(statement).executeBatch();
            batch.add("large", oversized);
            verify(statement, times(3)).executeBatch();
            batch.flush();
            verify(statement, times(3)).executeBatch();
            verify(statement).setBytes(2, oversized);
        }
    }

    @Test
    public void testSends_ReferencedRowsFirstAndDoesNotFlushAfterFailureOnClose() throws Exception {
        try (BoundedJdbcBatch payloads = new BoundedJdbcBatch(parent);
             BoundedJdbcBatch documents = new BoundedJdbcBatch(child, payloads)) {
            payloads.add("payload", new byte[]{1});
            documents.add("document", null);
            doThrow(new SQLException("failure")).when(child).executeBatch();
            Assert.assertThrows(SQLException.class, documents::flush);
            org.mockito.InOrder order = inOrder(parent, child);
            order.verify(parent).executeBatch();
            order.verify(child).executeBatch();
        }
        verify(child).executeBatch();
        verify(parent).executeBatch();
    }
}
