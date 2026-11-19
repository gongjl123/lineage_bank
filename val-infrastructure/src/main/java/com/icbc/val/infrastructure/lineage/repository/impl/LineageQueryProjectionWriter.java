package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Function;

/** 发布期间生成派生查询投影；此类不独立管理连接、事务或提交。 */
final class LineageQueryProjectionWriter {
    private static final String INSERT_INTO_SQL = "INSERT INTO ";

    private final Connection connection;
    private final LineageImportMapper mapper;
    private final ObjectMapper json;
    private final Function<String, String> table;
    private final boolean serverDigest;

    LineageQueryProjectionWriter(Connection connection, LineageImportMapper mapper, ObjectMapper json, Function<String, String> table, boolean serverDigest) {
        this.connection = connection;
        this.mapper = mapper;
        this.json = json;
        this.table = table;
        this.serverDigest = serverDigest;
    }

    void write(MappedLineageGraph projection, DatabaseRevision revision) throws SQLException, JsonProcessingException {
        write(projection,revision,()->{});
    }

    void write(MappedLineageGraph projection,DatabaseRevision revision,Runnable checkpoint) throws SQLException,JsonProcessingException {
        checkpoint.run();
        for (String name : List.of("query_state", "query_aliases", "query_edges", "query_nodes")) {
            mapper.clearProjection(table.apply(name));
        }
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + table.apply("query_nodes")
                + "(id,type,parent_id,sort_key,search_terms,detail) VALUES (?,?,?,?,?,?)"));
             var stream = projection.streamQueryNodes()) {
            var rows = stream.iterator();
            while (rows.hasNext()) {
                checkpoint.run();
                var row = rows.next();
                batch.add(row.get("id"), row.get("type"), row.get("parent_id"), row.get("sort_key"),
                        json.writeValueAsString(row.get("search_terms")), json.writeValueAsString(row.get("detail")));
            }
            batch.flush();
        }
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + table.apply("query_aliases")
                + "(id,canonical) VALUES (?,?)")); var stream = projection.streamQueryAliases()) {
            var rows = stream.iterator();
            while (rows.hasNext()) {
                checkpoint.run();
                var row = rows.next();
                batch.add(row.getKey(), row.getValue());
            }
            batch.flush();
        }
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + table.apply("query_edges")
                + "(id,level,source,target,value_edge,detail) VALUES (?,?,?,?,?,?)"));
             var stream = projection.streamQueryEdges()) {
            var rows = stream.iterator();
            while (rows.hasNext()) {
                checkpoint.run();
                var row = rows.next();
                batch.add(row.get("id"), row.get("level"), row.get("source"), row.get("target"),
                        Boolean.TRUE.equals(row.get("value_edge")) ? 1 : 0, json.writeValueAsString(row));
            }
            batch.flush();
        }
        new LineageQueryRecordWriter(connection, mapper, json, table.apply("query_records"), table.apply("query_contents"), table.apply("query_record_order"), serverDigest).write(projection, checkpoint);
        // 最后写入投影版本标记；任一步失败时，标记、投影数据和外层业务写入一起回滚。
        checkpoint.run();
        try (var statement = connection.prepareStatement(INSERT_INTO_SQL + table.apply("query_state")
                + "(id,format_version,epoch,revision,document_revision,catalog_version,publication_id) VALUES (1,5,?,?,?,?,?)")) {
            statement.setString(1, revision.epoch());
            statement.setLong(2, revision.revision());
            statement.setLong(3, revision.documentRevision());
            statement.setLong(4, revision.catalogVersion());
            statement.setString(5, revision.publicationId());
            statement.executeUpdate();
        }
    }
}
