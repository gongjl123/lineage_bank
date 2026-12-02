package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import com.alibaba.druid.pool.DruidPooledConnection;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class CoordinationJdbcScopeTest {

    @Test
    public void testNetworkTimeoutIsLocalToBorrowAndRestoredBeforeReturn() throws Exception {
        Connection connection = mock(Connection.class);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(connection, true, 10000)) {
            Assert.assertSame(connection, scope.connection());
            verify(connection).setNetworkTimeout(any(), eq(10000));
        }
        var order = inOrder(connection);
        order.verify(connection).getNetworkTimeout();
        order.verify(connection).setNetworkTimeout(any(), eq(10000));
        order.verify(connection).setNetworkTimeout(any(), eq(0));
        order.verify(connection).close();
        verify(connection, never()).abort(any());
    }

    @Test
    public void testStricterHostTimeoutIsPreservedAndUnsupportedNetworkIsNotTouched()
            throws Exception {
        Connection host = mock(Connection.class);
        when(host.getNetworkTimeout()).thenReturn(2000);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(host, true, 10000)) {
            Assert.assertSame(host, scope.connection());
        }
        verify(host, never()).setNetworkTimeout(any(), anyInt());
        Connection offline = mock(Connection.class);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(offline, false, 10000)) {
            Assert.assertSame(offline, scope.connection());
        }
        verify(offline, never()).getNetworkTimeout();
        verify(offline).close();
    }

    @Test
    public void testUnsupportedTimeoutFailsClosedAndReleasesTheBorrow() throws Exception {
        Connection connection = mock(Connection.class);
        doThrow(new SQLFeatureNotSupportedException("unsupported"))
                .when(connection)
                .setNetworkTimeout(any(), eq(10000));
        Assert.assertThrows(
                SQLFeatureNotSupportedException.class,
                () -> new CoordinationJdbcScope(connection, true, 10000));
        verify(connection).abort(any());
        verify(connection).close();
    }

    @Test
    public void testRestoreFailureDiscardsConnectionAndPreservesCleanupFailures() throws Exception {
        Connection connection = mock(Connection.class);
        CoordinationJdbcScope scope = new CoordinationJdbcScope(connection, true, 10000);
        SQLException restore = new SQLException("restore failed");
        doThrow(restore).when(connection).setNetworkTimeout(any(), eq(0));
        doThrow(new SQLException("abort failed")).when(connection).abort(any());
        doThrow(new SQLException("close failed")).when(connection).close();
        Assert.assertSame(restore, Assert.assertThrows(SQLException.class, scope::close));
        Assert.assertEquals(2, restore.getSuppressed().length);
        verify(connection).close();
    }

    @Test
    public void testDruidRestoreFailureClosesPhysicalConnectionBeforeReturningBorrow()
            throws Exception {
        DruidPooledConnection pooled = mock(DruidPooledConnection.class);
        Connection physical = mock(Connection.class);
        when(pooled.getConnection()).thenReturn(physical);
        CoordinationJdbcScope scope = new CoordinationJdbcScope(pooled, true, 10000);
        doThrow(new SQLException("restore failed")).when(pooled).setNetworkTimeout(any(), eq(0));
        Assert.assertThrows(SQLException.class, scope::close);
        var order = inOrder(physical, pooled);
        order.verify(physical).close();
        order.verify(pooled).close();
    }
}
