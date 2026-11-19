package com.icbc.val.infrastructure.lineage.repository.impl;

import com.alibaba.druid.pool.DruidPooledConnection;
import java.sql.Connection;
import java.sql.SQLException;

/** 为单次借出的协调连接临时设置网络等待上限，覆盖提交与回滚过程。 */
final class CoordinationJdbcScope implements AutoCloseable {
    private final Connection connection;
    private final int originalTimeout;
    private final boolean changed;

    CoordinationJdbcScope(Connection connection, boolean networkSupported, int networkTimeoutMillis)
            throws SQLException {
        this.connection = connection;
        try {
            originalTimeout = networkSupported ? connection.getNetworkTimeout() : 0;
            int timeout =
                    originalTimeout > 0
                            ? Math.min(originalTimeout, networkTimeoutMillis)
                            : networkTimeoutMillis;
            changed = networkSupported && timeout != originalTimeout;
            if (changed) {
                connection.setNetworkTimeout(Runnable::run, timeout);
            }
        } catch (SQLException | RuntimeException failure) {
            discard(failure);
            throw failure;
        }
    }

    Connection connection() {
        return connection;
    }

    @Override
    public void close() throws SQLException {
        try {
            if (changed) {
                connection.setNetworkTimeout(Runnable::run, originalTimeout);
            }
        } catch (SQLException | RuntimeException failure) {
            discard(failure);
            throw failure;
        }
        connection.close();
    }

    private void discard(Throwable failure) {
        // 无法确认超时设置已经恢复时，不能将该连接放回宿主连接池。
        try {
            if (connection instanceof DruidPooledConnection pooled) {
                pooled.getConnection().close();
            } else {
                connection.abort(Runnable::run);
            }
        } catch (SQLException | RuntimeException discardFailure) {
            failure.addSuppressed(discardFailure);
        } finally {
            try {
                connection.close();
            } catch (SQLException | RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }
    }
}
