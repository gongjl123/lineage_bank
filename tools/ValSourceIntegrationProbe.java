package com.icbc.val.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.PlainResult;
import com.icbc.val.common.exception.BizException;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.web.controller.lineage.LineageController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.postgresql.ds.PGSimpleDataSource;
import javax.sql.DataSource;
import java.util.Map;
import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Uses the reference Application scan and GlobalExceptionHandler, with a private database. */
public final class ValSourceIntegrationProbe {
    static DataSource source;
    @Configuration
    public static class HostConfig {
        @Bean public org.mybatis.spring.SqlSessionTemplate sqlSessionTemplate() {
            return com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(source);
        }
        @Bean public org.springframework.transaction.PlatformTransactionManager transactionManager() {
            return new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
        }
        @Bean("primaryDataSource") @Primary public DataSource primaryDataSource() { return source; }
    }
    @RestController
    public static class ExistingHostController {
        @GetMapping("/host/check") public PlainResult<?> check() { return PlainResult.buildSuccessResult("success", "host"); }
        @PostMapping("/host/write") public PlainResult<?> write() { return PlainResult.buildSuccessResult("success", "host-write"); }
        @GetMapping("/host/failure") public Object failure() { throw new BizException("HOST_EXPECTED", "host error"); }
    }

    public static void main(String[] args) throws Exception {
        var config = new ObjectMapper().readTree(System.in);
        var gauss = new PGSimpleDataSource();
        gauss.setURL(config.path("jdbc_url").asText());
        gauss.setUser(config.path("username").asText());
        gauss.setPassword(config.path("password").asText());
        source = gauss;
        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "gaussdb", args[0], new ObjectMapper(), true, "lineage_", false).close();
        try (var connection = source.getConnection(); var query = connection.createStatement()) {
            query.execute("CREATE TABLE documents(id TEXT PRIMARY KEY, value TEXT)");
            query.execute("INSERT INTO documents VALUES('host','preserved')");
        }
        var context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "lineage.database.backend", "gaussdb", "lineage.database.initialize-schema", "true",
                "lineage.database.table-prefix", "lineage_", "lineage.catalog.dqc-enabled", "false",
                "lineage.query.mode", "snapshot",
                "lineage.web.api-base", "/lineage-service")));
        // Compile this exact Application source from the reference project; no bridge or
        // component-loading adapter is supplied by the lineage source package.
        context.register(Class.forName("com.icbc.val.start.Application"), HostConfig.class);
        context.refresh();
        try {
            assertEquals(1, context.getBeansOfType(DataSource.class).size());
            assertSame(source, context.getBean("primaryDataSource"));
            assertFalse(context.containsBean("lineageDataSource"));
            Object statistics = context.getBean(LineageController.class).stats("mapped");
            assertEquals(PlainResult.class, statistics.getClass());
            assertNotNull(context.getBean("globalExceptionHandler"));
            assertEquals(LineageRepository.SCHEMA_VERSION, context.getBean(LineageRepository.class).schemaVersion());
            var reads = context.getBean(com.icbc.val.domain.model.lineage.repository.LineageReadRepository.class);
            assertEquals(context.getBean(LineageRepository.class).revision(),
                    reads.read(null, com.icbc.val.domain.model.lineage.repository.LineageReadRepository.ReadSession::revision));
            var evaluator = context.getBean(com.icbc.val.web.audit.expression.AuditValueExpressionEvaluator.class);
            var importMethod = java.util.Arrays.stream(LineageController.class.getDeclaredMethods())
                    .filter(method -> method.getName().equals("reassign")).findFirst().orElseThrow();
            var audit = importMethod.getAnnotation(com.icbc.val.web.audit.annotation.OperationAudit.class);
            assertEquals("job-audit", evaluator.evaluate(audit.targetId(), importMethod, new Object[importMethod.getParameterCount()], null,
                    PlainResult.buildSuccessResult("success", new com.icbc.val.api.lineage.dto.LineageImportJobDTO("job-audit"))));
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            mvc.perform(get("/icbc/val/host/check").contextPath("/icbc/val"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("host"))
                    .andExpect(header().doesNotExist("X-Lineage-Revision"));
            mvc.perform(post("/icbc/val/host/write").contextPath("/icbc/val"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("host-write"))
                    .andExpect(header().doesNotExist("X-Lineage-Revision"));
            mvc.perform(get("/icbc/val/host/failure").contextPath("/icbc/val"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("HOST_EXPECTED"));
            for (String path : java.util.List.of("health", "live", "ready", "schema/legacy")) {
                // The host GlobalExceptionHandler wraps unmapped paths in HTTP 200 errors.
                var missing = mvc.perform(get("/icbc/val/lineage-service/" + path).contextPath("/icbc/val"))
                        .andExpect(status().isOk()).andReturn();
                assertTrue(missing.getHandler() instanceof org.springframework.web.servlet.resource.ResourceHttpRequestHandler);
                assertTrue(missing.getResolvedException() instanceof org.springframework.web.servlet.resource.NoResourceFoundException);
                assertNotEquals("0", new ObjectMapper().readTree(missing.getResponse().getContentAsString()).path("code").asText());
            }
            for (String route : java.util.List.of("import", "validate", "import-jobs")) {
                var missing = mvc.perform(post("/icbc/val/lineage-service/" + route).contextPath("/icbc/val")
                        .contentType("application/json").content("{broken")).andReturn();
                assertFalse(missing.getHandler() instanceof org.springframework.web.method.HandlerMethod);
                assertNotEquals("0", new ObjectMapper().readTree(missing.getResponse().getContentAsString()).path("code").asText());
            }
            String content = """
                    {"line":"east","documents":[{"filename":"host-test.json","content":{
                    "script_name":"job.sql","derivations":[{"target":"YBT.T_EAST_YBT_JGGXB::ID",
                    "sources":["<p>EAST.BD_ORG_JGXXB::ID"],"transform_logic":{"p":{"expression":"ID"}}}]
                    }}]}
                    """;
            assertEquals(1, upload(mvc, content).path("added").asInt());
            mvc.perform(post("/icbc/val/lineage-service/asset-lineage/summary").contextPath("/icbc/val")
                    .contentType("application/json").content("{\"tableEnName\":\"T_EAST_YBT_JGGXB\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result.resolution.status").value("unique"))
                    .andExpect(jsonPath("$.result.data.upstreamCount").value(1));
            var revision = new com.icbc.val.api.lineage.dto.LineageRevisionDTO(0L, 1L, "epoch", "publication-audit", 1L);
            var bean = new org.springframework.beans.BeanWrapperImpl(revision);
            assertEquals("publication-audit", bean.getPropertyValue("publicationId"));
            mvc.perform(get("/icbc/val/lineage-service/stats").contextPath("/icbc/val").header("X-Lineage-Min-Revision", "999"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SNAPSHOT_REFRESHING"));
            try(var connection=source.getConnection();var query=connection.createStatement()) {
                for(String name:java.util.List.of("映射查询投影V1.sql","查询投影V1升级V2.sql","查询投影V2升级V3.sql","查询明细索引精简.sql","查询投影V3升级V4.sql"))
                    for(String sql:java.nio.file.Files.readString(java.nio.file.Path.of("..","..","deploy",name)).split(";"))if(!sql.isBlank())query.execute(sql);
            }
            var repository=context.getBean(LineageRepository.class);
            var lease=repository.acquireWrite("host-mode-initial",120000);
            try{repository.publishQueryProjection(context.getBean(com.icbc.val.app.api.impl.lineage.LineageServiceImpl.class).snapshot().mapped(),lease,repository.revision());}
            finally{repository.releaseWrite(lease);}
        } finally { context.close(); }
        var modeContext=new AnnotationConfigWebApplicationContext();modeContext.setServletContext(new MockServletContext());
        modeContext.getEnvironment().getPropertySources().addFirst(new MapPropertySource("mode-test",Map.of(
                "lineage.database.backend","gaussdb","lineage.database.table-prefix","lineage_","lineage.catalog.dqc-enabled","false",
                "lineage.web.api-base","/lineage-service")));
        modeContext.register(Class.forName("com.icbc.val.start.Application"),HostConfig.class);modeContext.refresh();
        try {
            var mode=modeContext.getBean(com.icbc.val.app.api.impl.lineage.LineageServiceImpl.class);
            assertNull(mode.snapshot().raw());assertNull(mode.snapshot().mapped());assertTrue(mode.snapshot().documents().isEmpty());
            assertEquals(1,modeContext.getBeansOfType(DataSource.class).size());assertSame(source,modeContext.getBean("primaryDataSource"));
            var mvc=MockMvcBuilders.webAppContextSetup(modeContext).build();
            mvc.perform(get("/icbc/val/lineage-service/stats").contextPath("/icbc/val")).andExpect(status().isOk()).andExpect(jsonPath("$.result.documents").value(1));
            assertEquals(1, upload(mvc, """
                    {"line":"east","documents":[{"filename":"host-mode.json","content":{"schema_version":"1.0","dataset_id":"host-mode","script_name":"host-mode.sql","derivations":[
                    {"target":"EAST.MODE::X","sources":[],"transform_logic":{}}]}}]}
                    """).path("added").asInt());
            mvc.perform(post("/icbc/val/lineage-service/asset-lineage/summary").contextPath("/icbc/val").contentType("application/json").content("{\"tableEnName\":\"MODE\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result.resolution.status").value("unique"));
            assertNull(mode.snapshot().raw());assertNull(mode.snapshot().mapped());assertTrue(mode.snapshot().documents().isEmpty());
            try(var connection=source.getConnection();var query=connection.createStatement();
                var rows=query.executeQuery("SELECT count(*) FROM lineage_upload_contents")) {
                assertTrue(rows.next());assertEquals(0,rows.getInt(1));
            }
        }finally{modeContext.close();}
        try (var connection = source.getConnection(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT value FROM documents WHERE id='host'")) {
            assertTrue(rows.next()); assertEquals("preserved", rows.getString(1));
        }
        System.out.println("PASS: actual host component scan, shared pool, PlainResult, on-demand property wiring and controlled publication");
    }
    private static com.fasterxml.jackson.databind.JsonNode upload(org.springframework.test.web.servlet.MockMvc mvc, String body) throws Exception {
        var json = new ObjectMapper(); var input = json.readTree(body);
        var manifest = json.createObjectNode(); var entries = manifest.putArray("documents");
        var contents = new java.util.ArrayList<byte[]>();
        for (var file : input.path("documents")) {
            byte[] bytes = json.writeValueAsBytes(file.get("content")); contents.add(bytes);
            entries.addObject().put("filename", file.path("filename").asText()).put("size", bytes.length);
        }
        String prefix = "/icbc/val/lineage-service";
        var created = mvc.perform(post(prefix + "/import-sessions").contextPath("/icbc/val").param("line", "east")
                .contentType("application/json").content(manifest.toString())).andExpect(status().isCreated()).andReturn();
        String id = json.readTree(created.getResponse().getContentAsString()).at("/result/id").asText();
        for (int index = 0; index < contents.size(); index++) {
            mvc.perform(put(prefix + "/import-sessions/" + id + "/files/" + index).contextPath("/icbc/val")
                    .contentType("application/octet-stream").content(contents.get(index)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0"));
        }
        var submitted = mvc.perform(post(prefix + "/import-sessions/" + id + "/submit").contextPath("/icbc/val"))
                .andExpect(status().isAccepted()).andReturn();
        String job = json.readTree(submitted.getResponse().getContentAsString()).at("/result/id").asText();
        for (int attempt = 0; attempt < 500; attempt++) {
            var response = mvc.perform(get(prefix + "/import-jobs/" + job).contextPath("/icbc/val"))
                    .andExpect(status().isOk()).andReturn();
            var value = json.readTree(response.getResponse().getContentAsString()).get("result");
            if (value.path("status").asText().equals("failed")) throw new AssertionError(value.toString());
            if (value.path("status").asText().equals("succeeded")) {
                var session = mvc.perform(get(prefix + "/import-sessions/" + id).contextPath("/icbc/val"))
                        .andExpect(status().isOk()).andReturn();
                if (json.readTree(session.getResponse().getContentAsString()).at("/result/status").asText().equals("succeeded"))
                    return value.get("result");
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Upload task did not finish");
    }

}
