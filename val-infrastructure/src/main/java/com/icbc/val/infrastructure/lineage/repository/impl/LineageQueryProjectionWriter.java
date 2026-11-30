package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 发布期间生成派生查询投影；此类不独立管理连接、事务或提交。 */
final class LineageQueryProjectionWriter {
    private static final String INSERT_INTO_SQL = "INSERT INTO ";
    private static final String NODES = "query_nodes";
    private static final String ALIASES = "query_aliases";
    private static final String EDGES = "query_edges";
    private static final String NODE_COLUMNS = "id,type,parent_id,sort_key,search_terms,detail";
    private static final String ALIAS_COLUMNS = "id,canonical";
    private static final String EDGE_COLUMNS = "id,level,source,target,value_edge,detail";
    private static final String STAGE_PREFIX = "lineage_move_";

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
        write(projection, revision, checkpoint, false);
    }

    void write(MappedLineageGraph projection, DatabaseRevision revision, Runnable checkpoint,
            boolean applicationReassignment) throws SQLException, JsonProcessingException {
        checkpoint.run();
        mapper.clearProjection(table.apply("query_state"));
        for (String name : List.of(ALIASES, EDGES, NODES)) {
            if (applicationReassignment) {
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("CREATE TEMPORARY TABLE " + STAGE_PREFIX + name
                            + " AS SELECT * FROM " + table.apply(name) + " WHERE 1=0");
                }
            } else {
                mapper.clearProjection(table.apply(name));
            }
        }
        Function<String, String> destination = applicationReassignment ? name -> STAGE_PREFIX + name : table;
        writeGraph(projection, destination, checkpoint);
        if (applicationReassignment) {
            merge(NODES, NODE_COLUMNS, checkpoint);
            merge(ALIASES, ALIAS_COLUMNS, checkpoint);
            merge(EDGES, EDGE_COLUMNS, checkpoint);
        }
        new LineageQueryRecordWriter(connection, mapper, json, table.apply("query_records"), table.apply("query_contents"), table.apply("query_record_order"), serverDigest).write(projection, checkpoint);
        checkpoint.run();
        writeRevision(revision);
    }

    private void writeGraph(MappedLineageGraph projection, Function<String, String> destination, Runnable checkpoint)
            throws SQLException, JsonProcessingException {
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + destination.apply(NODES)
                + "(" + NODE_COLUMNS + ") VALUES (?,?,?,?,?,?)"));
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
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + destination.apply(ALIASES)
                + "(" + ALIAS_COLUMNS + ") VALUES (?,?)")); var stream = projection.streamQueryAliases()) {
            var rows = stream.iterator();
            while (rows.hasNext()) {
                checkpoint.run();
                var row = rows.next();
                batch.add(row.getKey(), row.getValue());
            }
            batch.flush();
        }
        try (var batch = new BoundedJdbcBatch(connection.prepareStatement(INSERT_INTO_SQL + destination.apply(EDGES)
                + "(" + EDGE_COLUMNS + ") VALUES (?,?,?,?,?,?)"));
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
    }

    private void merge(String name, String columns, Runnable checkpoint) throws SQLException {
        String stage = STAGE_PREFIX + name;
        String live = table.apply(name);
        String matches = Arrays.stream(columns.split(",")).skip(1)
                .map(column -> "s." + column + " IS NOT DISTINCT FROM " + live + "." + column)
                .collect(Collectors.joining(" AND "));
        checkpoint.run();
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("CREATE UNIQUE INDEX " + stage + "_key ON " + stage + "(id)");
            statement.executeUpdate("DELETE FROM " + live + " WHERE NOT EXISTS (SELECT 1 FROM " + stage
                    + " s WHERE s.id=" + live + ".id AND " + matches + ")");
            checkpoint.run();
            statement.executeUpdate(INSERT_INTO_SQL + live + "(" + columns + ") SELECT " + columns
                    + " FROM " + stage + " s WHERE NOT EXISTS (SELECT 1 FROM " + live + " r WHERE r.id=s.id)");
            statement.executeUpdate("DROP TABLE " + stage);
        }
    }

    private void writeRevision(DatabaseRevision revision) throws SQLException {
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
