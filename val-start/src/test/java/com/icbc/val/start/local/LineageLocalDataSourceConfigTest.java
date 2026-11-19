package com.icbc.val.start.local;

import com.alibaba.druid.pool.DruidDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class LineageLocalDataSourceConfigTest {
    @Test
    public void testSchemaDqcApplicationsUseSameActualConnectionSchemaWithoutNameTables()
            throws Exception {
        try (var database = new GaussTestDatabase()) {
            try (var connection =
                            java.sql.DriverManager.getConnection(
                                    database.url, database.username, database.password);
                    var query = connection.createStatement()) {
                query.execute(
                        "CREATE TABLE dqc_obj_table(belong_app VARCHAR(100),is_use VARCHAR(1))");
                query.execute(
                        "INSERT INTO dqc_obj_table VALUES ('MANUAL_APP','Y'),('MANUAL_APP','Y')");
            }
            var configuration = new LineageLocalDataSourceConfig();
            org.springframework.test.util.ReflectionTestUtils.setField(
                    configuration, "schema", database.schema);
            String url = database.url.replaceAll("[?&]currentSchema=[^&]*", "");
            try (DruidDataSource source =
                    (DruidDataSource)
                            configuration.lineageDataSource(
                                    "gaussdb", url, database.username, database.password)) {
                try (var connection = source.getConnection()) {
                    assertEquals(database.schema, connection.getSchema());
                }
                var repository =
                        new com.icbc.val.infrastructure.lineage.repository.impl
                                .DqcMetadataRepositoryImpl(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis
                                        .sessions(source),
                                new org.springframework.jdbc.datasource
                                        .DataSourceTransactionManager(source),
                                "",
                                false,
                                5);
                assertEquals(java.util.List.of("MANUAL_APP"), repository.applications());
            }
        }
    }

    @Test
    public void testSchemaLocalConnectionUsesConfiguredSchemaForUnqualifiedDqcQueries()
            throws Exception {
        var configuration = new LineageLocalDataSourceConfig();
        org.springframework.test.util.ReflectionTestUtils.setField(
                configuration, "schema", "lineage_manual_test");
        try (DruidDataSource source =
                (DruidDataSource)
                        configuration.lineageDataSource(
                                "gaussdb",
                                "jdbc:postgresql://127.0.0.1:5432/test",
                                "user",
                                "password")) {
            assertEquals(
                    "lineage_manual_test",
                    source.getConnectProperties().getProperty("currentSchema"));
        }
    }

    @Test
    public void testDisabledTimeoutsAreNotReplacedByDruidDefaults() throws Exception {
        var configuration = new LineageLocalDataSourceConfig();
        setTimeout(configuration, "connectTimeoutSeconds", 0);
        setTimeout(configuration, "socketTimeoutSeconds", 0);
        try (DruidDataSource source =
                (DruidDataSource)
                        configuration.lineageDataSource(
                                "gaussdb",
                                "jdbc:postgresql://127.0.0.1:5432/test",
                                "user",
                                "password")) {
            assertEquals(-1, source.getConnectTimeout());
            assertEquals(-1, source.getSocketTimeout());
            assertEquals("0", source.getConnectProperties().getProperty("connectTimeout"));
            assertEquals("0", source.getConnectProperties().getProperty("socketTimeout"));
        }
    }

    @Test
    public void testPoolTimeoutsUseMillisecondsWhileDriverPropertiesUseSeconds() throws Exception {
        var configuration = new LineageLocalDataSourceConfig();
        setTimeout(configuration, "connectTimeoutSeconds", 17);
        setTimeout(configuration, "socketTimeoutSeconds", 23);
        try (DruidDataSource source =
                (DruidDataSource)
                        configuration.lineageDataSource(
                                "gaussdb",
                                "jdbc:postgresql://127.0.0.1:5432/test",
                                "user",
                                "password")) {
            assertEquals(17000, source.getConnectTimeout());
            assertEquals(23000, source.getSocketTimeout());
            assertEquals("17", source.getConnectProperties().getProperty("connectTimeout"));
            assertEquals("23", source.getConnectProperties().getProperty("socketTimeout"));
        }
        setTimeout(configuration, "socketTimeoutSeconds", Integer.MAX_VALUE);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        configuration.lineageDataSource(
                                "gaussdb",
                                "jdbc:postgresql://127.0.0.1:5432/test",
                                "user",
                                "password"));
    }

    private static void setTimeout(
            LineageLocalDataSourceConfig configuration, String name, int value) throws Exception {
        var field = LineageLocalDataSourceConfig.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setInt(configuration, value);
    }
}
