package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;

import com.icbc.val.infrastructure.lineage.local.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;
import static org.junit.Assert.*;

abstract class QueryProjectionFixture {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    protected final ObjectMapper json = new ObjectMapper();
    protected SQLiteDataSource source;
    protected LineageRepositoryImpl repository;
    protected MappedLineageGraph mapped;
    protected LineageGraph raw;
    protected List<LineageStoredDocumentDO> stored;

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        repository = LineageLocalStorage.open(source, "sqlite", "");
        execute("PRAGMA journal_mode=WAL");
        String ddl =
                (Files.readString(Path.of("..", "deploy", "映射查询投影V1.sql"))
                                + "\n"
                                + Files.readString(Path.of("..", "deploy", "查询投影V1升级V2.sql"))
                                + "\n"
                                + Files.readString(Path.of("..", "deploy", "查询投影V2升级V3.sql"))
                                + "\n"
                                + Files.readString(Path.of("..", "deploy", "查询明细索引精简.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V3升级V4.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V4升级V5.sql")))
                        .replace("lineage_", "");
        try (var connection = source.getConnection();
                var statement = connection.createStatement()) {
            for (String sql : ddl.split(";")) {
                if (!sql.isBlank()) {
                    statement.execute(sql);
                }
            }
        }
        // A -> C -> B is acyclic in raw. A -> B merges it into B <-> C.
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "mapped",
                        "mapped.sql",
                        List.of(
                                d(
                                        "S.C::ID",
                                        LineageSource.column("S.A::ID", "p"),
                                        LineageSource.column("S.A::ID", "filter")),
                                d("S.B::ID", LineageSource.column("S.C::ID", "p")),
                                d(
                                        "S.OUT::ID",
                                        LineageSource.column("S.A::MISSING", "p"),
                                        LineageSource.column("S.A::ID", "p"),
                                        LineageSource.constant("1", "p")),
                                d("S.OUT::N", LineageSource.column("S.Z::LOST", "p")),
                                d("S.KEEP::ID", LineageSource.column("S.KEEP::ID", "p")),
                                d("S.BD_ODS_ACCOUNT::ID", LineageSource.column("S.A::ID", "p"))),
                        Map.of("business_line", "east"));
        raw =
                new LineageGraph(
                        List.of(document),
                        List.of(),
                        relation -> !"filter".equals(relation.get("path")));
        stored =
                List.of(
                        new LineageStoredDocumentDO(
                                "mapped",
                                "east",
                                "mapped.json",
                                "hash",
                                json.readTree("{}"),
                                document,
                                List.of(),
                                Instant.now()));
        repository.replaceAll(stored, raw);
        var names =
                new NameDictionary(
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "ACCOUNT",
                                        "table_name_cn",
                                        "账户表",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "账户编号")),
                        List.of(),
                        "database",
                        null);
        mapped =
                new MappedLineageGraph(
                        raw,
                        new TableNameMapper(
                                Map.of("S.A", "S.B", "S.Z", "S.ABSENT"),
                                Map.of("S.A", List.of("mapping")),
                                "",
                                "",
                                "database",
                                null),
                        names);
    }

    protected void publish() {
        var lease = repository.acquireWrite(UUID.randomUUID().toString(), 120000);
        try {
            assertEquals(
                    repository.revision(),
                    repository.publishQueryProjection(mapped, lease, repository.revision()));
        } finally {
            repository.releaseWrite(lease);
        }
    }

    protected Map<String, Object> recordDetails() throws Exception {
        Map<String, Object> result = new TreeMap<>();
        try (var c = source.getConnection();
                var s = c.createStatement();
                var rows =
                        s.executeQuery(
                                "SELECT r.id,r.detail,c.detail FROM query_records r LEFT JOIN query_contents c ON c.id=r.content_id")) {
            while (rows.next()) {
                var detail =
                        rows.getString(3) == null
                                ? json.createObjectNode()
                                : (com.fasterxml.jackson.databind.node.ObjectNode)
                                        json.readTree(rows.getString(3));
                detail.setAll(
                        (com.fasterxml.jackson.databind.node.ObjectNode)
                                json.readTree(rows.getString(2)));
                result.put(rows.getString(1), detail);
            }
        }
        return result;
    }

    protected LineageReadRepositoryImpl reader(int rows, long bytes) {
        return new LineageReadRepositoryImpl(
                source,
                LineageLocalMyBatis.sessions(source),
                new DataSourceTransactionManager(source),
                "sqlite",
                "",
                "",
                new LineageReadLimitsDO(rows, bytes, 30));
    }

    protected void execute(String sql) throws Exception {
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.execute(sql);
        }
    }

    protected Derivation d(String target, LineageSource... sources) {
        return new Derivation(target, List.of(sources), Map.of(), Map.of());
    }

    protected void same(Object expected, Object actual) {
        try {
            assertEquals(
                    json.readTree(json.writeValueAsBytes(expected)),
                    json.readTree(json.writeValueAsBytes(actual)));
        } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
        }
    }

    protected void decorate(Map<String, Object> result) {
        result.put("lineage_view", "mapped");
        result.put("scope", "explicit_sources_with_table_mapping");
        result.put("mapping_rule", "table_mapping_and_same_name_field");
    }
}
