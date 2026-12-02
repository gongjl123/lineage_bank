package com.icbc.val.start.config;

import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.common.PlainResult;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

public class LineageSourceIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @ComponentScan(
            basePackages = {"com.icbc.val.app", "com.icbc.val.infrastructure", "com.icbc.val.web"})
    @Configuration
    @EnableWebMvc
    static class Host {
        static DataSource source;

        @Bean
        public org.mybatis.spring.SqlSessionTemplate sqlSessionTemplate() {
            return com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(source);
        }

        @Bean
        public org.springframework.transaction.PlatformTransactionManager transactionManager() {
            return new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
        }

        @Bean("primaryDataSource")
        @Primary
        public DataSource primaryDataSource() {
            return source;
        }

        @Bean
        public ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        public HostController hostController() {
            return new HostController();
        }

        @Bean
        public HostErrors hostErrors() {
            return new HostErrors();
        }
    }

    @RestController
    static class HostController {
        @GetMapping("/api/host")
        public Map<String, String> status() {
            return Map.of("host", "unchanged");
        }

        @GetMapping("/api/host/failure")
        public Object failure() {
            throw new RuntimeException("host error");
        }
    }

    @RestControllerAdvice
    static class HostErrors {
        @ExceptionHandler(Exception.class)
        public ResponseEntity<PlainResult<?>> failure() {
            return ResponseEntity.internalServerError()
                    .body(new PlainResult<>("HOST_ERROR", "host failure", null));
        }
    }

    @Test
    public void testSharesHostDatabaseWithoutChangingItsRoutesTablesOrConnectionOwnership()
            throws Exception {
        Path database = temporary.newFile("shared.sqlite3").toPath();
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + database);
        Host.source = source;
        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "", new ObjectMapper(), true, "lineage_", false)
                .close();
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE documents(id TEXT PRIMARY KEY,host_value TEXT)");
            sql.execute("INSERT INTO documents VALUES('host','original')");
        }
        AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource(
                                "test",
                                Map.of(
                                        "lineage.database.backend",
                                        "sqlite",
                                        "lineage.database.managed-data-source",
                                        "true",
                                        "lineage.database.table-prefix",
                                        "lineage_",
                                        "lineage.database.initialize-schema",
                                        "true",
                                        "lineage.query.mode",
                                        "snapshot",
                                        "lineage.catalog.dqc-enabled",
                                        "false",
                                        "lineage.upload.directory",
                                        temporary.newFolder("uploads").toString())));
        context.register(Host.class);
        context.refresh();
        try {
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            mvc.perform(get("/icbc/val/api/host").contextPath("/icbc/val"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.host").value("unchanged"))
                    .andExpect(header().doesNotExist("X-Lineage-Revision"));
            mvc.perform(get("/icbc/val/api/host/failure").contextPath("/icbc/val"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("HOST_ERROR"))
                    .andExpect(header().doesNotExist("X-Lineage-Revision"));
            mvc.perform(get("/icbc/val/lineage-service/stats").contextPath("/icbc/val"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0"))
                    .andExpect(jsonPath("$.result.documents").value(0))
                    .andExpect(header().string("X-Lineage-Revision", "0"));
            mvc.perform(
                            get("/icbc/val/lineage-service/stats")
                                    .contextPath("/icbc/val")
                                    .header("X-Lineage-Min-Revision", "999"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("SNAPSHOT_REFRESHING"));
            for (String route : java.util.List.of("import", "validate", "import-jobs")) {
                var missing =
                        mvc.perform(
                                        post("/icbc/val/lineage-service/" + route)
                                                .contextPath("/icbc/val")
                                                .contentType("application/json")
                                                .content("{\"documents\":[]}"))
                                .andExpect(status().isInternalServerError())
                                .andExpect(jsonPath("$.code").value("HOST_ERROR"))
                                .andReturn();
                assertFalse(
                        missing.getHandler()
                                instanceof org.springframework.web.method.HandlerMethod);
            }
            assertSame(source, context.getBean("primaryDataSource"));
            assertEquals(1, context.getBeansOfType(LineageServiceImpl.class).size());
            assertEquals(
                    com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION,
                    context.getBean(LineageRepository.class).schemaVersion());
            assertEquals(
                    0, context.getBean(LineageServiceImpl.class).snapshot().documents().size());
        } finally {
            context.close();
        }
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT host_value FROM documents WHERE id='host'")) {
            assertTrue(rows.next());
            assertEquals("original", rows.getString(1));
        }
    }
}
