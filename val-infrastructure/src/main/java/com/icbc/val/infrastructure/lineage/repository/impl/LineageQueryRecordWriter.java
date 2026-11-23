package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 按有界批次比较查询记录；事务和回滚由外层发布流程统一管理。 */
final class LineageQueryRecordWriter {
    private static final String INSERT_INTO_SQL = "INSERT INTO ";
    private static final String WHERE_SQL = " WHERE ";

    private static final Logger LOG = LoggerFactory.getLogger(LineageQueryRecordWriter.class);
    private static final String COLUMNS =
            "id,view_name,kind,ordinal,source,target,source_parent,target_parent,code,severity,search_text,detail,content_id";
    private static final String SEEN = "lineage_publication_record_ids";
    private final Connection connection;
    private final LineageImportMapper mapper;
    private final String table;
    private final String contentsTable;
    private final String orderTable;
    private final LineageQueryContentCodec codec;
    private final boolean serverDigest;
    private long inserted;
    private long updated;
    private long unchanged;
    private long reordered;
    private long lookupNanos;
    private long generationNanos;
    private long comparisonNanos;
    private long batchNanos;

    LineageQueryRecordWriter(
            Connection connection,
            LineageImportMapper mapper,
            ObjectMapper json,
            String table,
            String contentsTable,
            String orderTable,
            boolean serverDigest) {
        this.connection = connection;
        this.mapper = mapper;
        this.table = table;
        this.contentsTable = contentsTable;
        this.orderTable = orderTable;
        this.codec = new LineageQueryContentCodec(json);
        this.serverDigest = serverDigest;
    }

    void write(MappedLineageGraph projection, Runnable checkpoint)
            throws SQLException, JsonProcessingException {
        long started = System.nanoTime();
        boolean existing = mapper.hasQueryRecords(table);
        String insert =
                INSERT_INTO_SQL + table + "(" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        long removed = 0;
        long cleanupNanos = 0;
        if (!existing) {
            long cleanupStarted = System.nanoTime();
            removed = mapper.clearProjection(table);
            mapper.clearProjection(orderTable);
            mapper.clearProjection(contentsTable);
            cleanupNanos = System.nanoTime() - cleanupStarted;
        }
        // 将 ID 集合保存在数据库，避免在堆内存中保留全部已发布 ID。
        // 临时表的创建和删除处于调用方同一事务中，失败时随事务回滚。
        if (existing) {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate(
                        "CREATE TEMPORARY TABLE "
                                + SEEN
                                + " (id VARCHAR(255) NOT NULL, ordinal INTEGER NOT NULL)");
            }
        }
        try (var inserts = new BoundedJdbcBatch(connection.prepareStatement(insert));
                var contents =
                        new BoundedJdbcBatch(
                                connection.prepareStatement(
                                        INSERT_INTO_SQL
                                                + contentsTable
                                                + "(id,detail) VALUES (?,?)"));
                var seen =
                        new BoundedJdbcBatch(
                                connection.prepareStatement(
                                        INSERT_INTO_SQL
                                                + (existing ? SEEN : orderTable)
                                                + "(id,ordinal) VALUES (?,?)"));
                var stream = projection.streamQueryRecords()) {
            writeBatches(stream.iterator(), checkpoint, inserts, contents, seen, existing);
            long tailStarted = System.nanoTime();
            inserts.flush();
            seen.flush();
            batchNanos += System.nanoTime() - tailStarted;
        }
        checkpoint.run();
        if (existing) {
            long cleanupStarted = System.nanoTime();
            try (var statement = connection.createStatement()) {
                // ID 加载完成后一次性建立临时查找索引，避免逐行维护索引的开销。
                statement.executeUpdate("CREATE UNIQUE INDEX " + SEEN + "_key ON " + SEEN + "(id)");
                // 排序独立存储：移动页内位置不再为大 JSON 行及其检索索引生成新版本。
                if (serverDigest) {
                    reordered =
                            statement.executeUpdate(
                                    "UPDATE "
                                            + orderTable
                                            + " AS r SET ordinal=s.ordinal FROM "
                                            + SEEN
                                            + " AS s WHERE r.id=s.id AND r.ordinal<>s.ordinal");
                } else {
                    reordered =
                            statement.executeUpdate(
                                    "UPDATE "
                                            + orderTable
                                            + " SET ordinal=(SELECT ordinal FROM "
                                            + SEEN
                                            + WHERE_SQL
                                            + SEEN
                                            + ".id="
                                            + orderTable
                                            + ".id) WHERE EXISTS (SELECT 1 FROM "
                                            + SEEN
                                            + WHERE_SQL
                                            + SEEN
                                            + ".id="
                                            + orderTable
                                            + ".id AND "
                                            + SEEN
                                            + ".ordinal<>"
                                            + orderTable
                                            + ".ordinal)");
                }
                statement.executeUpdate(
                        INSERT_INTO_SQL
                                + orderTable
                                + "(id,ordinal) SELECT s.id,s.ordinal FROM "
                                + SEEN
                                + " s WHERE NOT EXISTS (SELECT 1 FROM "
                                + orderTable
                                + " r WHERE r.id=s.id)");
                statement.executeUpdate(
                        "DELETE FROM "
                                + orderTable
                                + " WHERE NOT EXISTS (SELECT 1 FROM "
                                + SEEN
                                + WHERE_SQL
                                + SEEN
                                + ".id="
                                + orderTable
                                + ".id)");
                removed =
                        statement.executeUpdate(
                                "DELETE FROM "
                                        + table
                                        + " WHERE NOT EXISTS (SELECT 1 FROM "
                                        + SEEN
                                        + WHERE_SQL
                                        + SEEN
                                        + ".id="
                                        + table
                                        + ".id)");
                statement.executeUpdate("DROP TABLE " + SEEN);
            }
            mapper.deleteUnusedContents(contentsTable, table);
            cleanupNanos = System.nanoTime() - cleanupStarted;
        }
        log(existing ? "incremental" : "initial", started, removed, cleanupNanos);
    }

    private void writeBatches(
            java.util.Iterator<LineageQueryRecordDO> rows,
            Runnable checkpoint,
            BoundedJdbcBatch inserts,
            BoundedJdbcBatch contents,
            BoundedJdbcBatch seen,
            boolean existing) throws SQLException, JsonProcessingException {
        long started = System.nanoTime();
        List<Pending> pending = new ArrayList<>();
        long bytes = 0;
        while (rows.hasNext()) {
            checkpoint.run();
            Pending row = values(rows.next());
            long size =
                    BoundedJdbcBatch.estimatedBytes(row.values())
                            + (row.sharedDetail() == null
                                    ? 0
                                    : 3L * row.sharedDetail().length());
            if (!pending.isEmpty() && bytes + size > BoundedJdbcBatch.MAX_BYTES) {
                flush(pending, inserts, contents, seen, existing);
                pending.clear();
                bytes = 0;
            }
            pending.add(row);
            bytes += size;
            if (pending.size() >= BoundedJdbcBatch.MAX_ROWS
                    || bytes >= BoundedJdbcBatch.MAX_BYTES) {
                flush(pending, inserts, contents, seen, existing);
                pending.clear();
                bytes = 0;
            }
        }
        if (!pending.isEmpty()) {
            flush(pending, inserts, contents, seen, existing);
        }
        // 生成包括流遍历、序列化及检查点；按批扣除 flush，避免逐条读取时钟。
        generationNanos = System.nanoTime() - started - batchNanos;
    }

    private void flush(
            List<Pending> pending,
            BoundedJdbcBatch inserts,
            BoundedJdbcBatch contents,
            BoundedJdbcBatch seen,
            boolean existing)
            throws SQLException {
        long started = System.nanoTime();
        var shared = new LinkedHashMap<String, String>();
        for (Pending row : pending) {
            if (row.sharedDetail() != null) {
                shared.put((String) row.values()[12], row.sharedDetail());
            }
        }
        if (!shared.isEmpty()) {
            var existingContents =
                    new HashSet<>(
                            mapper.selectContentIds(contentsTable, List.copyOf(shared.keySet())));
            for (var entry : shared.entrySet()) {
                if (!existingContents.contains(entry.getKey())) {
                    contents.add(entry.getKey(), entry.getValue());
                }
            }
            contents.flush();
        }
        var values = pending.stream().map(Pending::values).toList();
        if (!existing) {
            for (Object[] row : values) {
                inserts.add(row);
                seen.add(row[0], row[3]);
                inserted++;
            }
        } else {
            merge(values, inserts, seen);
        }
        batchNanos += System.nanoTime() - started;
    }

    private void merge(List<Object[]> pending, BoundedJdbcBatch inserts, BoundedJdbcBatch seen)
            throws SQLException {
        var previous = new HashMap<String, Object[]>();
        long lookupStarted = System.nanoTime();
        for (var row :
                mapper.selectQueryRecords(
                        table,
                        pending.stream().map(value -> (String) value[0]).toList(),
                        serverDigest)) {
            Object[] values = {
                row.id(),
                row.viewName(),
                row.kind(),
                row.ordinal(),
                optional(row.source()),
                optional(row.target()),
                optional(row.sourceParent()),
                optional(row.targetParent()),
                optional(row.code()),
                optional(row.severity()),
                row.searchText(),
                row.detail(),
                row.contentId()
            };
            previous.put(row.id(), serverDigest ? values : signature(values));
        }
        lookupNanos += System.nanoTime() - lookupStarted;
        List<Object[]> changed = new ArrayList<>();
        List<String> replaced = new ArrayList<>();
        for (Object[] row : pending) {
            seen.add(row[0], row[3]);
        }
        long comparisonStarted = System.nanoTime();
        for (Object[] row : pending) {
            Object[] old = previous.get(row[0]);
            if (old == null) {
                changed.add(row);
                inserted++;
            } else if (sameContent(old, signature(row))) {
                unchanged++;
            } else {
                replaced.add((String) row[0]);
                changed.add(row);
                updated++;
            }
        }
        comparisonNanos += System.nanoTime() - comparisonStarted;
        // 派生记录没有被其他表通过外键引用；在当前事务中用有界 DELETE
        // 及已有的批量 INSERT 流程替换变化记录。
        if (!replaced.isEmpty()) {
            mapper.deleteQueryRecords(table, replaced);
        }
        for (Object[] row : changed) {
            inserts.add(row);
        }
    }

    private Pending values(LineageQueryRecordDO row) throws JsonProcessingException {
        var content = codec.split(row);
        return new Pending(
                new Object[] {
                    row.id(),
                    row.view(),
                    row.kind().name(),
                    Math.toIntExact(row.ordinal()),
                    optional(row.source()),
                    optional(row.target()),
                    optional(row.sourceParent()),
                    optional(row.targetParent()),
                    optional(row.code()),
                    optional(row.severity()),
                    optional(row.searchText()),
                    content.detail(),
                    content.id()
                },
                content.sharedDetail());
    }

    private record Pending(Object[] values, String sharedDetail) {}

    private static boolean sameContent(Object[] previous, Object[] next) {
        // Signatures are local to this batch. Every field except the pagination ordinal must match.
        Object[] withoutOldOrder = previous.clone();
        withoutOldOrder[3] = next[3];
        return Arrays.equals(withoutOldOrder, next);
    }

    private static Object[] signature(Object[] values) {
        Object[] result = values.clone();
        result[10] = digest(optional((String) values[10]));
        result[11] = digest((String) values[11]);
        return result;
    }

    // 可选检索列统一以 NULL 表示没有值，保持 A/PG 兼容模式下的比较结果一致。
    private static String optional(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static String digest(String value) {
        if (value == null) {
            return null;
        }
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("MD5")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JDK does not provide MD5", failure);
        }
    }

    private void log(String mode, long started, long removed, long cleanupNanos) {
        LOG.info(
                "Lineage query records mode={} inserted={} updated={} unchanged={} reordered={} removed={} lookup_ms={} cleanup_ms={} elapsed_ms={} generation_ms={} comparison_ms={} batch_io_ms={}",
                mode,
                inserted,
                updated,
                unchanged,
                reordered,
                removed,
                lookupNanos / 1_000_000L,
                cleanupNanos / 1_000_000L,
                (System.nanoTime() - started) / 1_000_000L,
                generationNanos / 1_000_000L,
                comparisonNanos / 1_000_000L,
                (batchNanos - lookupNanos - comparisonNanos) / 1_000_000L);
    }
}
