package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings;

import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.pool.DruidPooledConnection;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

public class CoordinationJdbcScopeIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testNetworkTimeoutIsLocalToBorrowAndRestoredBeforeReturn() throws Exception {
        Connection connection = mock(Connection.class);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(connection, true, 10000)) {
            assertSame(connection, scope.connection());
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
    public void testStricterHostTimeoutIsPreservedAndSqliteDoesNotNeedNetworkTimeoutSupport()
            throws Exception {
        Connection host = mock(Connection.class);
        when(host.getNetworkTimeout()).thenReturn(2000);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(host, true, 10000)) {
            assertSame(host, scope.connection());
        }
        verify(host, never()).setNetworkTimeout(any(), anyInt());
        Connection sqlite = mock(Connection.class);
        try (CoordinationJdbcScope scope = new CoordinationJdbcScope(sqlite, false, 10000)) {
            assertSame(sqlite, scope.connection());
        }
        verify(sqlite, never()).getNetworkTimeout();
        verify(sqlite).close();
    }

    @Test
    public void testUnsupportedTimeoutFailsClosedAndReleasesTheBorrow() throws Exception {
        Connection connection = mock(Connection.class);
        doThrow(new SQLFeatureNotSupportedException("unsupported"))
                .when(connection)
                .setNetworkTimeout(any(), eq(10000));
        assertThrows(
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
        assertSame(restore, assertThrows(SQLException.class, scope::close));
        assertEquals(2, restore.getSuppressed().length);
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
        assertThrows(SQLException.class, scope::close);
        var order = inOrder(physical, pooled);
        order.verify(physical).close();
        order.verify(pooled).close();
    }

    @Test
    public void testSaturatedDruidPoolUsesHostConnectionWaitLimit() throws Exception {
        try (DruidDataSource source = new DruidDataSource()) {
            source.setDriverClassName("org.sqlite.JDBC");
            source.setUrl("jdbc:sqlite:" + temporary.newFile());
            source.setMaxActive(1);
            source.setInitialSize(1);
            source.setMaxWait(100);
            LineageRepositoryImpl repository =
                    com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                            source,
                            new LineageStorageSettings("sqlite", "", new ObjectMapper()),
                            true,
                            "",
                            false,
                            1,
                            1000);
            try (Connection held = source.getConnection()) {
                long start = System.nanoTime();
                assertThrows(LineageStorageException.class, repository::revision);
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertTrue("elapsed=" + elapsed, elapsed < 2500);
                assertEquals(100, source.getMaxWait());
            }
            assertNotNull(repository.revision());
        }
    }

    @Test
    public void testInvalidCoordinationLimitsFailBeforeOpeningConnections() {
        var source = mock(javax.sql.DataSource.class);
        for (int[] values : new int[][] {{0, 1000}, {61, 1000}, {1, 999}, {1, 120001}}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                    source,
                                    new LineageStorageSettings(
                                            "gaussdb", "test", new ObjectMapper()),
                                    false,
                                    "",
                                    false,
                                    values[0],
                                    values[1]));
        }
        verifyZeroInteractions(source);
    }
}
