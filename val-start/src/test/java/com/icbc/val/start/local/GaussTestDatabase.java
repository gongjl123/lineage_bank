package com.icbc.val.start.local;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.util.UUID;

/** 真实 GaussDB 测试使用独占 schema，不访问或清空业务 schema。 */
final class GaussTestDatabase implements AutoCloseable {
    final String schema = "lineage_unit_" + UUID.randomUUID().toString().replace("-", "");
    final String url;
    final String username;
    final String password;

    GaussTestDatabase() throws Exception {
        String configured = System.getenv("LINEAGE_TEST_GAUSS_CONFIG");
        Path path =
                configured == null
                        ? Path.of("../var/gaussdb-test/connection.json")
                        : Path.of(configured);
        if (!Files.exists(path)) {
            throw new IllegalStateException("请通过 LINEAGE_TEST_GAUSS_CONFIG 指定本地 GaussDB 测试连接文件。");
        }
        var config = new ObjectMapper().readTree(Files.readString(path).replace("\uFEFF", ""));
        String source = config.path("jdbc_url").asText();
        if (source.contains("currentSchema=")) {
            url = source.replaceAll("currentSchema=[^&]*", "currentSchema=" + schema);
        } else {
            url = source + (source.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        }
        username = config.path("username").asText();
        password = config.path("password").asText();
        try (var connection = DriverManager.getConnection(source, username, password);
                var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + schema);
        }
    }

    @Override
    public void close() throws Exception {
        if (!schema.matches("lineage_unit_[a-f0-9]{32}")) {
            throw new IllegalStateException("Unexpected test schema");
        }
        try (var connection = DriverManager.getConnection(url, username, password);
                var sql = connection.createStatement()) {
            sql.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
