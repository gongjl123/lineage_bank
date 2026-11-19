package com.icbc.val.infrastructure.lineage.repository.impl;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;

/** 限制 JDBC 驱动中待执行参数的规模；批次执行不单独提交事务。 */
final class BoundedJdbcBatch implements AutoCloseable {
    static final int MAX_ROWS = 500;
    static final long MAX_BYTES = 4L * 1024 * 1024;

    private final PreparedStatement statement;
    private final BoundedJdbcBatch prerequisite;
    private final java.util.function.LongConsumer executed;
    private int rows;
    private long bytes;

    BoundedJdbcBatch(PreparedStatement statement) {
        this(statement, null);
    }

    BoundedJdbcBatch(PreparedStatement statement, BoundedJdbcBatch prerequisite) {
        this(statement, prerequisite, ignored -> {});
    }

    BoundedJdbcBatch(
            PreparedStatement statement,
            BoundedJdbcBatch prerequisite,
            java.util.function.LongConsumer executed) {
        this.statement = statement;
        this.prerequisite = prerequisite;
        this.executed = executed;
    }

    void add(Object... values) throws SQLException {
        long size = estimatedBytes(values);
        if (rows > 0 && bytes + size > MAX_BYTES) {
            flush();
        }
        for (int index = 0; index < values.length; index++) {
            Object value = values[index];
            if (value instanceof byte[] data) {
                statement.setBytes(index + 1, data);
            } else if (value instanceof Integer number) {
                statement.setInt(index + 1, number);
            } else if (value instanceof Timestamp timestamp) {
                statement.setTimestamp(index + 1, timestamp);
            } else {
                statement.setString(index + 1, (String) value);
            }
        }
        statement.addBatch();
        rows++;
        bytes += size;
        // 单条参数超过估算上限时独立执行，不能静默截断数据。
        if (rows >= MAX_ROWS || bytes >= MAX_BYTES) {
            flush();
        }
    }

    static long estimatedBytes(Object[] values) {
        // 按 UTF-8 保守估算参数大小；该值不是驱动或本地内存的实测占用。
        long size = 64L + 16L * values.length;
        for (Object value : values) {
            if (value instanceof byte[] data) {
                size += data.length;
            } else if (value instanceof String text) {
                size += 3L * text.length();
            } else {
                size += 16L;
            }
        }
        return size;
    }

    void flush() throws SQLException {
        if (rows == 0) {
            return;
        }
        if (prerequisite != null) {
            prerequisite.flush();
        }
        statement.executeBatch();
        statement.clearBatch();
        statement.clearParameters();
        int completed = rows;
        rows = 0;
        bytes = 0;
        executed.accept(completed);
    }

    @Override
    public void close() throws SQLException {
        // 关闭时不执行待写批次；前面发生异常后应回滚，而不是继续发送写入。
        statement.close();
    }
}
