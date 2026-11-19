package com.icbc.val.infrastructure.config;

import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import javax.sql.DataSource;
import java.util.Map;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class LineageStorageConfigIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testDefaultsWithOnlyHostDataSource() throws Exception {
        SQLiteDataSource source = initializedSource("defaults.sqlite3");
        try (var context = context(source, Map.of())) {
            context.refresh();
            assertEquals(
                    com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO.defaults(),
                    context.getBean(
                            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO.class));
            assertEquals(
                    3600,
                    context.getBean(
                                    com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO
                                            .class)
                            .maxCalculationSeconds());
            assertEquals(
                    1,
                    context.getBeansOfType(
                                    com.icbc.val.domain.model.lineage.repository
                                            .DqcMetadataRepository.class)
                            .size());
            assertSame(source, context.getBean("primaryDataSource"));
        }
    }

    @Test
    public void testOverridesWithDqcDisabledAndCustomPublicationLimit() throws Exception {
        SQLiteDataSource source = initializedSource("overrides.sqlite3");
        try (var context =
                context(
                        source,
                        Map.of(
                                "lineage.catalog.dqc-enabled",
                                "false",
                                "lineage.publication.max-calculation-seconds",
                                "120",
                                "lineage.publication.max-documents",
                                "20"))) {
            context.refresh();
            assertTrue(
                    context.getBeansOfType(
                                    com.icbc.val.domain.model.lineage.repository
                                            .DqcMetadataRepository.class)
                            .isEmpty());
            var limits =
                    context.getBean(
                            com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO.class);
            assertEquals(120, limits.maxCalculationSeconds());
            assertEquals(20, limits.maxDocuments());
        }
    }

    private SQLiteDataSource initializedSource(String filename) throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile(filename));
        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "", new ObjectMapper(), true, "lineage_", false)
                .close();
        return source;
    }

    @Test
    public void testResolveSchemaWithExistingHostConnection() throws Exception {
        DataSource source = mock(DataSource.class);
        var connection = mock(java.sql.Connection.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getSchema()).thenReturn("fsisval");
        var config = new LineageStorageConfig();
        var method =
                LineageStorageConfig.class.getDeclaredMethod(
                        "resolveSchema", DataSource.class, String.class, String.class);
        method.setAccessible(true);
        assertEquals("fsisval", method.invoke(config, source, "gaussdb", ""));
        verify(connection).close();
        verify(connection, never()).createStatement();
        assertEquals(
                "explicit_schema", method.invoke(config, source, "gaussdb", "explicit_schema"));
        verify(source, times(1)).getConnection();
    }

    @Test
    public void testRejectsEmptyHostPrefixBeforeOpeningAConnection() throws Exception {
        DataSource source = mock(DataSource.class);
        try (var context = context(source, Map.of("lineage.database.table-prefix", ""))) {
            assertThrows(
                    org.springframework.beans.factory.BeanCreationException.class,
                    context::refresh);
            verify(source, never()).getConnection();
        }
    }

    @Test
    public void testUsesExistingPrimaryPoolAndDoesNotCloseItOrSelectAnotherPool() throws Exception {
        SQLiteDataSource selected = new SQLiteDataSource();
        selected.setUrl("jdbc:sqlite:" + temporary.newFile("host.sqlite3"));
        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        selected, "sqlite", "", new ObjectMapper(), true, "lineage_", false)
                .close();
        DataSource unrelated = mock(DataSource.class);
        try (var context =
                context(selected, Map.of("lineage.database.initialize-schema", "true"))) {
            context.registerBean("unrelatedDataSource", DataSource.class, () -> unrelated);
            context.refresh();
            assertEquals(
                    LineageRepository.SCHEMA_VERSION,
                    context.getBean(LineageRepository.class).schemaVersion());
            var reads =
                    context.getBean(
                            com.icbc.val.domain.model.lineage.repository.LineageReadRepository
                                    .class);
            assertEquals(
                    context.getBean(LineageRepository.class).revision(),
                    reads.read(
                            null,
                            com.icbc.val.domain.model.lineage.repository.LineageReadRepository
                                            .ReadSession
                                    ::revision));
            assertEquals(2, context.getBeansOfType(DataSource.class).size());
            assertFalse(context.containsBean("lineageDataSource"));
            verify(unrelated, never()).getConnection();
        }
        try (var connection = selected.getConnection();
                var query = connection.createStatement();
                var rows = query.executeQuery("SELECT version FROM lineage_schema_version")) {
            assertTrue(rows.next());
            assertEquals(LineageRepository.SCHEMA_VERSION, rows.getInt(1));
        }
    }

    @Test
    public void testHostNeverCreatesTablesEvenWhenAnOldInitializationFlagIsPresent()
            throws Exception {
        SQLiteDataSource selected = new SQLiteDataSource();
        selected.setUrl("jdbc:sqlite:" + temporary.newFile("uninitialized.sqlite3"));
        try (var context =
                context(selected, Map.of("lineage.database.initialize-schema", "true"))) {
            assertThrows(
                    org.springframework.beans.factory.BeanCreationException.class,
                    context::refresh);
        }
        try (var connection = selected.getConnection();
                var query = connection.createStatement();
                var rows =
                        query.executeQuery(
                                "SELECT count(*) FROM sqlite_master WHERE type='table' AND name LIKE 'lineage_%'")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }

    private AnnotationConfigApplicationContext context(
            DataSource source, Map<String, Object> settings) {
        var context = new AnnotationConfigApplicationContext();
        var properties = new java.util.LinkedHashMap<String, Object>(settings);
        properties.put("lineage.database.backend", "sqlite");
        context.getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("test", properties));
        context.registerBean("primaryDataSource", DataSource.class, () -> source);
        context.registerBean("objectMapper", ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(
                "sqlSessionTemplate",
                org.mybatis.spring.SqlSessionTemplate.class,
                () ->
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                source));
        context.registerBean(
                "transactionManager",
                org.springframework.transaction.PlatformTransactionManager.class,
                () -> new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        context.register(LineageStorageConfig.class);
        return context;
    }
}
