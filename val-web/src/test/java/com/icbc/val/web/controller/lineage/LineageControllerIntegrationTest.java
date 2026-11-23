package com.icbc.val.web.controller.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.icbc.val.api.lineage.param.LineageDeleteDocumentsParam;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.api.lineage.param.LineageReassignmentParam;
import com.icbc.val.api.lineage.param.LineageUploadManifestParam;

import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageQueryServiceImpl;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;

import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.icbc.val.web.exception.LineageExceptionHandler;

import org.junit.Test;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class LineageControllerIntegrationTest extends LineageControllerFixture {
    @Test
    public void testUploadGroupKeepsStagedFilesAfterPartialFailure() throws Exception {
        byte[] content = "{}".getBytes(StandardCharsets.UTF_8);
        String manifest = json.writeValueAsString(Map.of("documents", List.of(
                Map.of("filename", "first.json", "size", content.length),
                Map.of("filename", "second.json", "size", content.length),
                Map.of("filename", "empty.json", "size", 0))));
        MvcResult created = mvc.perform(post("/lineage-service/import-sessions")
                        .contentType(MediaType.APPLICATION_JSON).content(manifest))
                .andExpect(status().isCreated()).andReturn();
        String session = json.readTree(created.getResponse().getContentAsString())
                .path("result").path("id").asText();
        String batch = "/lineage-service/import-sessions/{id}/files/batch";
        String statusPath = "/lineage-service/import-sessions/{id}";
        MockMultipartFile first = new MockMultipartFile("0", "first.json", "application/json", content);
        mvc.perform(multipart(batch, session).file(first).file(first))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.code").value("LINEAGE_INVALID_DATA"));
        mvc.perform(get(statusPath, session)).andExpect(jsonPath("$.result.uploaded").value(0));
        mvc.perform(multipart(batch, session).file(first)
                        .file(new MockMultipartFile("1", "second.json", "application/json", new byte[1])))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.code").value("LINEAGE_INVALID_DATA"));
        mvc.perform(get(statusPath, session))
                .andExpect(jsonPath("$.result.files[0].uploaded").value(true))
                .andExpect(jsonPath("$.result.files[1].uploaded").value(false));
        mvc.perform(multipart(batch, session)
                        .file(new MockMultipartFile("1", "second.json", "application/json", content))
                        .file(new MockMultipartFile("2", "empty.json", "application/json", new byte[0])))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value(2));
        mvc.perform(get(statusPath, session)).andExpect(jsonPath("$.result.uploaded").value(3));
    }

    @Test
    public void testUploadGroupAcceptsOneHundredFiftyFiles() throws Exception {
        var documents = json.createArrayNode();
        for (int index = 0; index < 150; index++) {
            documents.addObject().put("filename", index + ".json").put("size", 0);
        }
        var created = mvc.perform(post("/lineage-service/import-sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("documents", documents))))
                .andExpect(status().isCreated()).andReturn();
        String session = json.readTree(created.getResponse().getContentAsString())
                .path("result").path("id").asText();
        var group = multipart("/lineage-service/import-sessions/{id}/files/batch", session);
        for (int index = 0; index < 150; index++) {
            group.file(new MockMultipartFile(String.valueOf(index), index + ".json", "application/json", new byte[0]));
        }
        mvc.perform(group).andExpect(status().isOk()).andExpect(jsonPath("$.result").value(150));
        mvc.perform(get("/lineage-service/import-sessions/{id}", session))
                .andExpect(jsonPath("$.result.uploaded").value(150));
    }

    @Test
    public void testUploadGroupRejectsCountAndByteLimitBeforeStaging() throws Exception {
        String batch = "/lineage-service/import-sessions/{id}/files/batch";
        mvc.perform(multipart(batch, "unused"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.code").value("LINEAGE_INVALID_DATA"));
        var tooMany = multipart(batch, "unused");
        for (int index = 0; index < 151; index++) {
            tooMany.file(new MockMultipartFile(String.valueOf(index), "file.json", "application/json", new byte[0]));
        }
        mvc.perform(tooMany)
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.code").value("LINEAGE_INVALID_DATA"));
        byte[] oversize = new byte[16 * 1024 * 1024 + 1];
        mvc.perform(multipart(batch, "unused")
                        .file(new MockMultipartFile("0", "file.json", "application/json", oversize)))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    public void testUploadSessionCreationDoesNotWaitForTheImportServiceMonitor() throws Exception {
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // Publication holds this monitor while its database commit finishes. Upload admission
            // only needs the published catalog and must remain available during that interval.
            synchronized (store) {
                var created =
                        executor.submit(
                                () ->
                                        mvc.perform(
                                                        post("/lineage-service/import-sessions")
                                                                .param("line", "east")
                                                                .contentType(
                                                                        MediaType.APPLICATION_JSON)
                                                                .content(
                                                                        "{\"documents\":[{\"filename\":\"empty.json\",\"size\":0}]}"))
                                                .andExpect(status().isCreated())
                                                .andExpect(jsonPath("$.code").value("0"))
                                                .andReturn());
                created.get(3, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    public void testRawReadEndpointsReportBudgetsAndVersionChangesWithoutSnapshotFallback()
            throws Exception {
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            store.importFiles(
                    List.of(
                            new com.icbc.val.domain.model.lineage.ImportFile(
                                    BusinessLine.EAST,
                                    "raw.json",
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
        var sessions =
                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(dataSource);
        var transactions =
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
        var reads =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        dataSource,
                        sessions,
                        transactions,
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var filtered =
                MockMvcBuilders.standaloneSetup(
                                new LineageController(
                                        store,
                                        jobs,
                                        uploads,
                                        new LineageQueryServiceImpl(store, reads, true)))
                        .addInterceptors(
                                new com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor(
                                        store, json))
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
        var response =
                filtered.perform(
                                get("/lineage-service/graph")
                                        .param("id", "table:S.ORG")
                                        .param("view", "raw"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.result.root").value("table:S.ORG"))
                        .andReturn();
        assertEquals(
                Long.toString(store.snapshot().revision().revision()),
                response.getResponse().getHeader("X-Lineage-Revision"));
        filtered.perform(
                        post("/lineage-service/nodes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"view\":\"raw\",\"kind\":\"table\",\"fetchNum\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.list.length()").value(1));
        var limited =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        dataSource,
                        sessions,
                        transactions,
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(1, 16 * 1024 * 1024, 30));
        var bounded =
                MockMvcBuilders.standaloneSetup(
                                new LineageController(
                                        store,
                                        jobs,
                                        uploads,
                                        new LineageQueryServiceImpl(store, limited, true)))
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
        bounded.perform(
                        get("/lineage-service/node")
                                .param("id", "table:S.ORG")
                                .param("view", "raw"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("LINEAGE_READ_LIMIT"));
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE data_state SET revision=revision+1,publication_id='read-http-test'");
        }
        var changed =
                filtered.perform(
                                get("/lineage-service/node")
                                        .param("id", "table:S.ORG")
                                        .param("view", "raw"))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("SNAPSHOT_REFRESHING"))
                        .andReturn();
        assertEquals("2", changed.getResponse().getHeader("Retry-After"));
    }

    @Test
    public void testRecordEndpointsKeepPagesVersionHeadersAndExplicitProjectionErrors()
            throws Exception {
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            store.importFiles(
                    List.of(
                            new com.icbc.val.domain.model.lineage.ImportFile(
                                    BusinessLine.EAST,
                                    "records.json",
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
        var sessions =
                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(dataSource);
        var tx = new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
        var reads =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        dataSource,
                        sessions,
                        tx,
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var filtered =
                MockMvcBuilders.standaloneSetup(
                                new LineageController(
                                        store,
                                        jobs,
                                        uploads,
                                        new LineageQueryServiceImpl(
                                                store, reads, true, true, true, true)))
                        .addInterceptors(
                                new com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor(
                                        store, json))
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
        filtered.perform(get("/lineage-service/stats").param("view", "raw"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("LINEAGE_PROJECTION_NOT_READY"));
        String ddl =
                (java.nio.file.Files.readString(Path.of("..", "deploy", "映射查询投影V1.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V1升级V2.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V2升级V3.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V3升级V4.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V4升级V5.sql")))
                        .replace("lineage_", "");
        try (var c = dataSource.getConnection();
                var s = c.createStatement()) {
            for (String sql : ddl.split(";")) {
                if (!sql.isBlank()) {
                    s.execute(sql);
                }
            }
        }
        var lease = repository.acquireWrite("http-query-records", 120000);
        try {
            repository.publishQueryProjection(
                    store.snapshot().mapped(), lease, store.snapshot().revision());
        } finally {
            repository.releaseWrite(lease);
        }
        org.springframework.test.util.ReflectionTestUtils.setField(store, "readRepository", reads);
        org.springframework.test.util.ReflectionTestUtils.setField(
                store, "detailReadEnabled", true);
        var current = store.snapshot();
        String documentId = current.documents().keySet().iterator().next();
        org.springframework.test.util.ReflectionTestUtils.setField(
                store,
                "snapshot",
                new com.icbc.val.domain.model.lineage.LineageSnapshot(
                        null,
                        null,
                        Map.of(),
                        current.catalog(),
                        current.catalogVersion(),
                        current.revision()));
        filtered.perform(
                        post("/lineage-service/document-files")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"fetchNum\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.allTotal").value(1))
                .andExpect(jsonPath("$.result.page.list[0].datasetId").value(documentId));
        filtered.perform(
                        post("/lineage-service/document-files")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"fetchNum\":1,\"begNum\":100}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.page.totalNum").value(1))
                .andExpect(jsonPath("$.result.page.list.length()").value(0));
        filtered.perform(
                        get("/lineage-service/document")
                                .param("id", documentId)
                                .param("original", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.datasetId").value(documentId))
                .andExpect(jsonPath("$.result.content.derivations").isArray());
        filtered.perform(get("/lineage-service/document").param("id", documentId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.manifest.datasetId").value(documentId))
                .andExpect(jsonPath("$.result.content.derivations").isArray());
        filtered.perform(
                        post("/lineage-service/document-files/reassign/preview")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        List.of(
                                                                Map.of(
                                                                        "datasetId",
                                                                        documentId,
                                                                        "hash",
                                                                        current.documents()
                                                                                .get(documentId)
                                                                                .hash())),
                                                        "targetLine",
                                                        "ybt"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.canApply").value(true))
                .andExpect(jsonPath("$.result.previewToken").isNotEmpty());
        upload(filtered, importBody("preparation.json", document("preparation")), "east", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.graphAnalysisPending").value(true))
                .andExpect(jsonPath("$.result.result.stats.documents").value(1));
        for (String view : List.of("raw", "mapped")) {
            var result =
                    filtered.perform(get("/lineage-service/stats").param("view", view))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.result.documents").value(1))
                            .andReturn();
            assertEquals(
                    Long.toString(store.snapshot().revision().revision()),
                    result.getResponse().getHeader("X-Lineage-Revision"));
            filtered.perform(
                            post("/lineage-service/evidence")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "id",
                                                            "table:S.ORG",
                                                            "view",
                                                            view,
                                                            "fetchNum",
                                                            1))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.list.length()").value(1));
            filtered.perform(
                            post("/lineage-service/definitions")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "id",
                                                            "table:S.ORG",
                                                            "view",
                                                            view,
                                                            "fetchNum",
                                                            1))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.list.length()").value(1));
            filtered.perform(
                            post("/lineage-service/business-tags")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "id",
                                                            "column:S.ORG::X",
                                                            "view",
                                                            view,
                                                            "fetchNum",
                                                            1))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.list.length()").value(1));
            filtered.perform(
                            get("/lineage-service/business-lineage")
                                    .param("id", "column:S.ORG::X")
                                    .param("tag", "保函")
                                    .param("view", view)
                                    .param("direction", "upstream")
                                    .param("depth", "3")
                                    .param("scopeMode", "proven"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.nodes.length()").value(4))
                    .andExpect(jsonPath("$.result.businessFilter.status").value("applied"));
            filtered.perform(
                            get("/lineage-service/business-lineage")
                                    .param("id", "column:S.ORG::X")
                                    .param("tag", "保函")
                                    .param("view", view)
                                    .param("direction", "upstream")
                                    .param("depth", "3")
                                    .param("scopeMode", "legacy"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.nodes.length()").value(5));
            filtered.perform(
                            post("/lineage-service/evidence")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "id",
                                                            "column:S.ODS::X",
                                                            "view",
                                                            view,
                                                            "fetchNum",
                                                            10,
                                                            "businessTag",
                                                            "保函",
                                                            "businessRoot",
                                                            "column:S.ORG::X"))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.list.length()").value(2));
        }
        try (var c = dataSource.getConnection();
                var s = c.createStatement()) {
            s.executeUpdate("UPDATE query_state SET format_version=1");
        }
        filtered.perform(get("/lineage-service/stats").param("view", "raw"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("LINEAGE_PROJECTION_NOT_READY"));
        try (var c = dataSource.getConnection();
                var s = c.createStatement()) {
            s.executeUpdate(
                    "UPDATE data_state SET revision=revision+1,publication_id='records-http'");
        }
        filtered.perform(get("/lineage-service/stats").param("view", "raw"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SNAPSHOT_REFRESHING"));
    }

    @Test
    public void testOnDemandStartupAndPublicationLimitsKeepHttpQueriesOnCommittedMetadata()
            throws Exception {
        store.importFiles(
                List.of(
                        new com.icbc.val.domain.model.lineage.ImportFile(
                                BusinessLine.EAST, "mode-seed.json", document("mode-seed"))),
                false);
        String ddl =
                (java.nio.file.Files.readString(Path.of("..", "deploy", "映射查询投影V1.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V1升级V2.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V2升级V3.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V3升级V4.sql"))
                                + "\n"
                                + java.nio.file.Files.readString(
                                        Path.of("..", "deploy", "查询投影V4升级V5.sql")))
                        .replace("lineage_", "");
        try (var c = dataSource.getConnection();
                var s = c.createStatement()) {
            for (String sql : ddl.split(";")) {
                if (!sql.isBlank()) {
                    s.execute(sql);
                }
            }
        }
        var lease = repository.acquireWrite("mode-initial", 120000);
        try {
            repository.publishQueryProjection(
                    store.snapshot().mapped(), lease, store.snapshot().revision());
        } finally {
            repository.releaseWrite(lease);
        }
        var reads =
                new com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl(
                        dataSource,
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                dataSource),
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                dataSource),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var mode =
                new LineageServiceImpl(
                        repository,
                        new LineageDocumentConverter(
                                new LineageJsonParser(),
                                new LineageSchemaValidator(),
                                new LineageSemanticValidator()),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        "on-demand",
                        reads,
                        new com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO(
                                1, 536870912, 500000, 2000000, 300));
        try (var modeJobs =
                        new com.icbc.val.app.api.impl.lineage.LineageImportJobServiceImpl(mode);
                var modeUploads =
                        new com.icbc.val.app.api.impl.lineage.LineageUploadServiceImpl(
                                1, 2, 3, 3600, repository, modeJobs)) {
            var http =
                    MockMvcBuilders.standaloneSetup(
                                    new LineageController(
                                            mode,
                                            modeJobs,
                                            modeUploads,
                                            new LineageQueryServiceImpl(
                                                    mode,
                                                    reads,
                                                    false,
                                                    false,
                                                    false,
                                                    false,
                                                    "on-demand")))
                            .addInterceptors(
                                    new com.icbc.val.web.interceptors
                                            .LineageSnapshotReadInterceptor(mode, json))
                            .setControllerAdvice(new LineageExceptionHandler())
                            .build();
            http.perform(get("/lineage-service/stats"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.documents").value(1));
            upload(http, importBody("mode-new.json", document("mode-new")), "east", false)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.status").value("failed"))
                    .andExpect(jsonPath("$.result.error").isNotEmpty());
            http.perform(get("/lineage-service/stats"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.documents").value(1));
            assertNull(mode.snapshot().raw());
            assertNull(mode.snapshot().mapped());
            assertTrue(mode.snapshot().documents().isEmpty());
        }
    }

    @Test
    public void testRemovedDirectJsonRoutesLeaveUploadAndProgressHandlersAvailable()
            throws Exception {
        var before = repository.revision();
        for (String endpoint : List.of("import", "validate", "import-jobs")) {
            mvc.perform(
                            post("/lineage-service/" + endpoint)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{"))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(get("/lineage-service/import-jobs/missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        assertEquals(before, repository.revision());
        assertTrue(repository.sharedRecords("jobs", false, 100).isEmpty());
    }

    @Test
    public void testRemovedOperationalEndpointsHaveNoHandlerWhileBusinessQueriesRemainAvailable()
            throws Exception {
        for (String path :
                List.of(
                        "/lineage-service/health",
                        "/lineage-service/live",
                        "/lineage-service/ready",
                        "/lineage-service/schema/lineage")) {
            mvc.perform(get(path)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/lineage-service/documents")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/lineage-service/import-project")).andExpect(status().isNotFound());
        mvc.perform(
                        post("/lineage-service/document-files")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.ofEntries())))
                .andExpect(status().isOk());
        mvc.perform(get("/lineage-service/stats")).andExpect(status().isOk());
    }

    @Test
    public void testBusinessScopeMatchesEvidenceAndRefreshesAfterImport() throws Exception {
        var fixture = json.readTree(getClass().getResourceAsStream("/business-scope.json"));
        String root = "column:S.ORG::X";
        String middle = "column:S.ODS::X";
        String source = "column:S.A::X";
        String request =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(Map.of("filename", "scope.json", "content", fixture))));
        upload(mvc, request, "east", false).andExpect(status().isOk());
        for (String view : List.of("raw", "mapped")) {
            mvc.perform(
                            post("/lineage-service/business-tags")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.ofEntries(
                                                            Map.entry("id", root),
                                                            Map.entry("view", view)))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.totalNum").value(3))
                    .andExpect(jsonPath("$.result.page.list[0].candidateBranchCount").value(1));
            mvc.perform(
                            get("/lineage-service/business-lineage")
                                    .param("id", root)
                                    .param("tag", "保函")
                                    .param("direction", "upstream")
                                    .param("depth", "3")
                                    .param("view", view))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.businessFilter.status").value("applied"))
                    .andExpect(jsonPath("$.result.nodes.length()").value(4))
                    .andExpect(jsonPath("$.result.edges.length()").value(3))
                    .andExpect(jsonPath("$.result.businessPropagated").value(false))
                    .andExpect(jsonPath("$.result.candidateBusiness").value(true));
            mvc.perform(
                            get("/lineage-service/business-lineage")
                                    .param("id", root)
                                    .param("tag", "保函")
                                    .param("direction", "upstream")
                                    .param("depth", "3")
                                    .param("view", view)
                                    .param("scopeMode", "legacy"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.businessFilter.status").value("legacy"))
                    .andExpect(jsonPath("$.result.nodes.length()").value(5));
            mvc.perform(
                            post("/lineage-service/evidence")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.ofEntries(
                                                            Map.entry("id", middle),
                                                            Map.entry("source", source),
                                                            Map.entry("target", middle),
                                                            Map.entry("businessRoot", root),
                                                            Map.entry("businessTag", "保函"),
                                                            Map.entry("view", view)))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.totalNum").value(1))
                    .andExpect(jsonPath("$.result.page.list[0].path").value("p1"));
            for (String search : List.of("p1", "p3")) {
                mvc.perform(
                                post("/lineage-service/evidence")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                json.writeValueAsString(
                                                        Map.ofEntries(
                                                                Map.entry("id", middle),
                                                                Map.entry("source", source),
                                                                Map.entry("target", middle),
                                                                Map.entry("businessRoot", root),
                                                                Map.entry("businessTag", "保函"),
                                                                Map.entry("view", view),
                                                                Map.entry("q", search)))))
                        .andExpect(status().isOk())
                        .andExpect(
                                jsonPath("$.result.page.totalNum")
                                        .value("p1".equals(search) ? 1 : 0));
            }
            mvc.perform(
                            post("/lineage-service/evidence")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.ofEntries(
                                                            Map.entry("id", middle),
                                                            Map.entry("source", source),
                                                            Map.entry("target", middle),
                                                            Map.entry("businessRoot", root),
                                                            Map.entry("businessTag", "保函"),
                                                            Map.entry("view", view),
                                                            Map.entry("begNum", 2)))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.page.list.length()").value(0));
            mvc.perform(
                            get("/lineage-service/business-upstream")
                                    .param("id", root)
                                    .param("tag", "信用证")
                                    .param("depth", "3")
                                    .param("view", view))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.nodes.length()").value(3));
        }
        for (String endpoint :
                List.of(
                        "/lineage-service/business-lineage",
                        "/lineage-service/business-upstream")) {
            mvc.perform(
                            get(endpoint)
                                    .param("id", root)
                                    .param("tag", "保函")
                                    .param("scopeMode", "invalid"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        }
        mvc.perform(
                        post("/lineage-service/evidence")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of("id", root, "scopeMode", "invalid"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("LINEAGE_INVALID_DATA"));
        var previous = store.snapshot();
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                        fixture.at("/derivations/0/transform_logic/p"))
                .put("expression", "COALESCE(T.X,'')");
        var selected = store.snapshot().documents().values().iterator().next();
        request =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(
                                        Map.of(
                                                "filename",
                                                "scope.json",
                                                "content",
                                                fixture,
                                                "decision",
                                                Map.of(
                                                        "action",
                                                        "update",
                                                        "target_id",
                                                        selected.id(),
                                                        "expected_hash",
                                                        selected.hash(),
                                                        "incoming_hash",
                                                        com.icbc.val.domain.model.lineage.util
                                                                .LineageDigestUtils.sha256(
                                                                fixture.toString()))))));
        upload(mvc, request, "east", false).andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/business-lineage")
                                .param("id", root)
                                .param("tag", "保函")
                                .param("direction", "upstream")
                                .param("depth", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.businessFilter.status").value("fallback"))
                .andExpect(jsonPath("$.result.nodes.length()").value(5));
        assertEquals(
                "applied",
                ((Map<?, ?>)
                                previous.mapped()
                                        .business()
                                        .fieldLineage(root, "保函", "upstream", 3, 120, false, 1000)
                                        .get("business_filter"))
                        .get("status"));
    }

    @Test
    public void testImportEndpointsRequireExplicitSameNameChoiceAndKeepIndependentSources()
            throws Exception {
        var original =
                json.valueToTree(
                        Map.of(
                                "script_name",
                                "job.sql",
                                "derivations",
                                List.of(
                                        Map.of(
                                                "target",
                                                "S.OUT::C",
                                                "sources",
                                                List.of("<p>S.A::C"),
                                                "transform_logic",
                                                Map.of("p", Map.of("expression", "C"))))));
        var incoming = json.readTree(original.toString().replace("S.A::C", "S.B::C"));
        String first =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(Map.of("filename", "a/job.json", "content", original))));
        String second =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(Map.of("filename", "b/job.json", "content", incoming))));
        upload(mvc, first, "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.added").value(1));
        var preview =
                upload(mvc, second, "east", true)
                        .andExpect(status().isOk())
                        .andExpect(
                                jsonPath("$.result.result.issues[0].code")
                                        .value("IMPORT_NAME_CONFLICT"))
                        .andExpect(
                                jsonPath(
                                                "$.result.result.issues[0].data.files[0].candidates[0].modified_targets")
                                        .value(1))
                        .andReturn();
        upload(mvc, second, "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("failed"));
        assertEquals(1, store.snapshot().documents().size());
        String incomingHash =
                json.readTree(preview.getResponse().getContentAsString())
                        .at("/result/result/issues/0/data/files/0/incoming_hash")
                        .asText();
        String add =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(
                                        Map.of(
                                                "filename",
                                                "b/job.json",
                                                "content",
                                                incoming,
                                                "decision",
                                                Map.of(
                                                        "action",
                                                        "add",
                                                        "incoming_hash",
                                                        incomingHash)))));
        upload(mvc, add, "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.added").value(1));
        assertEquals(2, store.snapshot().documents().size());
        assertEquals(2, store.snapshot().raw().node("column:S.OUT::C").get("upstream_count"));
        upload(mvc, second, "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.unchanged").value(1));
    }

    @Test
    public void testServes6QueryAndDocumentContractsWithout2eRoutes() throws Exception {
        upload(mvc, importBody("sample", document("sample")), "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.changed").value(1));
        upload(mvc, importBody("issue", issueDocument()), "east", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.changed").value(1));

        ok("/lineage-service/lines");
        ok("/lineage-service/stats");
        ok("/lineage-service/stats?view=raw");
        ok("/lineage-service/table-mappings?q=S&offset=0&limit=10");
        ok("/lineage-service/mapping-status?q=S&offset=0&limit=10");
        ok("/lineage-service/nodes?kind=table&line=east");
        ok("/lineage-service/nodes?kind=column&parent_id=table:S.B&view=raw");
        ok("/lineage-service/node?id=column:S.B::X");
        ok("/lineage-service/node?id=column:S.B::X&view=raw");
        ok("/lineage-service/graph?id=column:S.B::X&direction=both&depth=3");
        ok("/lineage-service/trace?id=table:S.B&direction=upstream&depth=3&view=raw");
        ok("/lineage-service/impact?id=table:S.A");
        ok("/lineage-service/impact?id=table:S.A&view=raw");
        ok("/lineage-service/associated-tables?id=table:S.B");
        ok("/lineage-service/associated-tables?id=table:S.B&view=raw");
        ok("/lineage-service/table-path?id=table:S.A&target=table:S.B&direction=downstream");
        ok(
                "/lineage-service/table-path?id=table:S.A&target=table:S.B&direction=downstream&view=raw");
        ok("/lineage-service/evidence?id=column:S.B::X&q=SELECT");
        ok("/lineage-service/evidence?id=column:S.B::X&view=raw");
        ok("/lineage-service/definitions?id=column:S.B::X");
        ok("/lineage-service/definitions?id=column:S.B::X&view=raw");
        ok("/lineage-service/issues");
        ok("/lineage-service/issues?view=raw");
        ok("/lineage-service/document-files");
        ok("/lineage-service/document-files?line=east&q=sample");
        ok("/lineage-service/document?id=east:sample");
        ok("/lineage-service/document?id=east:sample&original=true");
        ok("/lineage-service/import-limits");

        var tags =
                new LineageQueryServiceImpl(store)
                        .businessTags("", 0, 20, "column:S.B::X", "mapped")
                        .page()
                        .getList();
        assertFalse(tags.isEmpty());
        String tag = tags.get(0).name();
        mvc.perform(
                        post("/lineage-service/business-tags")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(Map.entry("q", tag)))))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/business-upstream")
                                .param("id", "column:S.B::X")
                                .param("tag", tag))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/business-lineage")
                                .param("id", "column:S.B::X")
                                .param("tag", tag)
                                .param("direction", "both"))
                .andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/business-branches")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("id", "column:S.B::X"),
                                                        Map.entry("tag", tag)))))
                .andExpect(status().isOk());
        ok("/lineage-service/business-label-evidence?id=column:S.B::X");
        mvc.perform(
                        post("/lineage-service/nodes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("kind", "column"),
                                                        Map.entry("businessTag", tag)))))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/graph")
                                .param("id", "column:S.B::X")
                                .param("businessTag", tag))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/table-path")
                                .param("id", "table:S.A")
                                .param("target", "table:S.B")
                                .param("direction", "downstream")
                                .param("businessTag", tag))
                .andExpect(status().isOk());

        upload(mvc, importBody("preview", document("preview")), "std", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.dryRun").value(true));
        MvcResult jobResult =
                upload(mvc, importBody("job", document("job")), "ybt", false)
                        .andExpect(status().isOk())
                        .andReturn();
        String job =
                json.readTree(jobResult.getResponse().getContentAsString())
                        .path("result")
                        .get("id")
                        .asText();
        await(job);
        mvc.perform(get("/lineage-service/import-jobs/{id}", job))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("succeeded"));

        String hash = store.snapshot().documents().get("east:sample").hash();
        List<LineageDocumentSelectionParam> selected =
                List.of(new LineageDocumentSelectionParam("east:sample", hash));
        var preview =
                controller
                        .previewReassignment(new LineageReassignmentParam(selected, "standard", ""))
                        .getResult();
        String reassignment =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                selected,
                                "target_line",
                                "standard",
                                "preview_token",
                                preview.previewToken()));
        mvc.perform(
                        post("/lineage-service/document-files/reassign/preview")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        selected,
                                                        "target_line",
                                                        "standard"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.canApply").value(true));
        MvcResult reassigned =
                mvc.perform(
                                post("/lineage-service/document-files/reassign")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(reassignment))
                        .andExpect(status().isAccepted())
                        .andReturn();
        String reassignmentJob =
                json.readTree(reassigned.getResponse().getContentAsString())
                        .path("result")
                        .get("id")
                        .asText();
        await(reassignmentJob);
        assertEquals(1, ((Map<?, ?>) wire(jobs.get(reassignmentJob)).get("result")).get("changed"));

        mvc.perform(
                        delete("/lineage-service/documents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"ids\":[\"standard:sample\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.changed").value(1));
        mvc.perform(post("/lineage-service/import-project")).andExpect(status().isNotFound());
        mvc.perform(get("/lineage-service/e2e/catalog")).andExpect(status().isNotFound());
        mvc.perform(get("/lineage-service/stats?view=invalid"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(get("/lineage-service/schema/unknown")).andExpect(status().isNotFound());

        new LineageReassignmentParam(null, "east", null);
        new LineageDeleteDocumentsParam(null);
        new LineageUploadManifestParam(null);
    }

    @Test
    public void testStreamsUploadSessionIntoBackgroundImport() throws Exception {
        byte[] raw = document("uploaded").getBytes(StandardCharsets.UTF_8);
        String manifest =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(
                                        Map.of(
                                                "filename",
                                                "folder/uploaded.json",
                                                "size",
                                                raw.length,
                                                "last_modified",
                                                1))));
        MvcResult created =
                mvc.perform(
                                post("/lineage-service/import-sessions?line=std")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(manifest))
                        .andExpect(status().isCreated())
                        .andReturn();
        String session =
                json.readTree(created.getResponse().getContentAsString())
                        .path("result")
                        .get("id")
                        .asText();
        mvc.perform(get("/lineage-service/import-sessions/{id}", session))
                .andExpect(status().isOk());
        mvc.perform(
                        put("/lineage-service/import-sessions/{id}/files/0", session)
                                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                                .content(raw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.uploaded").value(true));
        MvcResult submitted =
                mvc.perform(post("/lineage-service/import-sessions/{id}/submit", session))
                        .andExpect(status().isAccepted())
                        .andReturn();
        String job =
                json.readTree(submitted.getResponse().getContentAsString())
                        .path("result")
                        .get("id")
                        .asText();
        await(job);
        assertEquals(1, store.snapshot().documents().size());

        byte[] second = document("cancel").getBytes(StandardCharsets.UTF_8);
        String secondManifest =
                json.writeValueAsString(
                        Map.of(
                                "documents",
                                List.of(Map.of("filename", "cancel.json", "size", second.length))));
        MvcResult cancel =
                mvc.perform(
                                post("/lineage-service/import-sessions?line=east")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(secondManifest))
                        .andExpect(status().isCreated())
                        .andReturn();
        String cancelId =
                json.readTree(cancel.getResponse().getContentAsString())
                        .path("result")
                        .get("id")
                        .asText();
        mvc.perform(delete("/lineage-service/import-sessions/{id}", cancelId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("cancelled"));
    }

    @Test
    public void testRejectsInvalidUploadManifestWithoutChangingThePublication() throws Exception {
        var before = store.snapshot().revision();
        mvc.perform(
                        post("/lineage-service/import-sessions?line=east")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"documents\":[{\"filename\":\"\",\"size\":5}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")))
                .andExpect(
                        jsonPath(
                                "$.result.detail",
                                org.hamcrest.Matchers.containsString("文件名不能为空")));
        assertEquals(before, store.snapshot().revision());
        assertTrue(store.snapshot().documents().isEmpty());
    }

    @Test
    public void testPaginatesDocumentManifestsWithStableDocumentRevisionAndBoundedPageSize()
            throws Exception {
        var documents = new java.util.ArrayList<Map<String, Object>>();
        for (int index = 0; index < 211; index++) {
            String id = String.format(java.util.Locale.ROOT, "job-%03d", index);
            documents.add(Map.of("filename", id + ".json", "content", json.readTree(document(id))));
        }
        upload(mvc, json.writeValueAsString(Map.of("documents", documents)), "east", false)
                .andExpect(status().isOk());
        var first =
                json.readTree(
                                mvc.perform(
                                                post("/lineage-service/document-files")
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content(
                                                                json.writeValueAsString(
                                                                        Map.ofEntries(
                                                                                Map.entry(
                                                                                        "line",
                                                                                        "east"),
                                                                                Map.entry(
                                                                                        "q", "job"),
                                                                                Map.entry(
                                                                                        "fetchNum",
                                                                                        200),
                                                                                Map.entry(
                                                                                        "begNum",
                                                                                        1)))))
                                        .andExpect(status().isOk())
                                        .andExpect(jsonPath("$.result.page.totalNum").value(211))
                                        .andExpect(
                                                jsonPath("$.result.page.list.length()").value(200))
                                        .andExpect(
                                                jsonPath("$.result.page.list[0].datasetId")
                                                        .value("east:job-000"))
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("result");
        var second =
                json.readTree(
                                mvc.perform(
                                                post("/lineage-service/document-files")
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content(
                                                                json.writeValueAsString(
                                                                        Map.ofEntries(
                                                                                Map.entry(
                                                                                        "line",
                                                                                        "east"),
                                                                                Map.entry(
                                                                                        "q", "job"),
                                                                                Map.entry(
                                                                                        "fetchNum",
                                                                                        200),
                                                                                Map.entry(
                                                                                        "begNum",
                                                                                        2)))))
                                        .andExpect(status().isOk())
                                        .andExpect(jsonPath("$.result.page.totalNum").value(211))
                                        .andExpect(jsonPath("$.result.page.pageNum").value(2))
                                        .andExpect(
                                                jsonPath("$.result.page.list.length()").value(11))
                                        .andExpect(
                                                jsonPath("$.result.page.list[0].datasetId")
                                                        .value("east:job-200"))
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("result");
        var ids = new java.util.HashSet<String>();
        first.path("page")
                .path("list")
                .forEach(item -> assertTrue(ids.add(item.path("datasetId").asText())));
        second.path("page")
                .path("list")
                .forEach(item -> assertTrue(ids.add(item.path("datasetId").asText())));
        assertEquals(211, ids.size());
        assertEquals(first.path("revision"), second.path("revision"));
        assertFalse(first.at("/revision/epoch").asText().isBlank());
        assertEquals(
                store.snapshot().revision().documentRevision(),
                first.at("/revision/documentRevision").asLong());
        mvc.perform(
                        post("/lineage-service/document-files")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(Map.entry("fetchNum", 201)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/document-files")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("line", "east"),
                                                        Map.entry("q", "job-20"),
                                                        Map.entry("fetchNum", 5)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.page.totalNum").value(10))
                .andExpect(jsonPath("$.result.allTotal").value(211))
                .andExpect(jsonPath("$.result.page.list.length()").value(5));

        Map<String, Object> patch =
                Map.of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.B")));
        wire(
                store.publishCatalog(
                        patch,
                        String.valueOf(wire(store.previewCatalog(patch)).get("previewToken"))));
        var afterCatalog =
                json.readTree(
                                mvc.perform(
                                                post("/lineage-service/document-files")
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content(
                                                                json.writeValueAsString(
                                                                        Map.ofEntries(
                                                                                Map.entry(
                                                                                        "fetchNum",
                                                                                        1)))))
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("result");
        assertEquals(
                first.at("/revision/documentRevision"),
                afterCatalog.at("/revision/documentRevision"));
        assertTrue(
                afterCatalog.at("/revision/revision").asLong()
                        > first.at("/revision/revision").asLong());
        upload(mvc, importBody("extra", document("extra")), "east", false)
                .andExpect(status().isOk());
        var afterImport =
                json.readTree(
                                mvc.perform(
                                                post("/lineage-service/document-files")
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content(
                                                                json.writeValueAsString(
                                                                        Map.ofEntries(
                                                                                Map.entry(
                                                                                        "fetchNum",
                                                                                        1)))))
                                        .andExpect(status().isOk())
                                        .andExpect(jsonPath("$.result.page.totalNum").value(212))
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("result");
        assertTrue(
                afterImport.at("/revision/documentRevision").asLong()
                        > first.at("/revision/documentRevision").asLong());
    }

    @Test
    public void testRejectsInvalidDocumentMutationsBeforeRegisteringJobsOrChangingData()
            throws Exception {
        upload(mvc, importBody("sample", document("sample")), "east", false)
                .andExpect(status().isOk());
        var before = store.snapshot();
        var existingJobs =
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        var existingInputs =
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        for (String endpoint :
                List.of(
                        "/lineage-service/document-files/reassign/preview",
                        "/lineage-service/document-files/reassign")) {
            for (String body :
                    List.of(
                            "{}",
                            "{\"documents\":null,\"target_line\":\"standard\"}",
                            "{\"documents\":[],\"target_line\":\"standard\"}",
                            "{\"documents\":[null],\"target_line\":\"standard\"}",
                            "{\"documents\":[{}],\"target_line\":\"standard\"}",
                            "{\"documents\":[{\"dataset_id\":\" \",\"hash\":\"hash\"}],\"target_line\":\"standard\"}",
                            "{\"documents\":[{\"dataset_id\":\"east:sample\"}],\"target_line\":\"standard\"}",
                            "{\"documents\":[{\"dataset_id\":\"east:sample\",\"hash\":\" \"}],\"target_line\":\"standard\"}",
                            "{\"documents\":[{\"dataset_id\":\"east:sample\",\"hash\":\"hash\"}]}",
                            "{\"documents\":[{\"dataset_id\":\"east:sample\",\"hash\":\"hash\"}],\"target_line\":\" \"}")) {
                // Provide a token so submission tests also prove that its inherited field
                // constraints run.
                var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(body);
                request.put("preview_token", "provided");
                mvc.perform(
                                post(endpoint)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(request.toString()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
            }
        }
        var selected =
                List.of(
                        new LineageDocumentSelectionParam(
                                "east:sample", before.documents().get("east:sample").hash()));
        for (String token : List.of("", " ")) {
            mvc.perform(
                            post("/lineage-service/document-files/reassign")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "documents",
                                                            selected,
                                                            "target_line",
                                                            "standard",
                                                            "preview_token",
                                                            token))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")))
                    .andExpect(
                            jsonPath(
                                    "$.result.detail",
                                    org.hamcrest.Matchers.containsString("请先预览条线更正")));
        }
        mvc.perform(
                        post("/lineage-service/document-files/reassign")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        selected,
                                                        "target_line",
                                                        "standard"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/document-files/reassign/preview")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        selected,
                                                        "target_line",
                                                        "unknown"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        for (String body :
                List.of(
                        "{}",
                        "{\"ids\":null}",
                        "{\"ids\":[]}",
                        "{\"ids\":[null]}",
                        "{\"ids\":[\"\"]}",
                        "{\"ids\":[\"east:sample\",\" \"]}")) {
            mvc.perform(
                            delete("/lineage-service/documents")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        }
        mvc.perform(
                        delete("/lineage-service/documents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"ids\":[\"already-deleted\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.changed").value(0));
        assertSame(before, store.snapshot());
        assertEquals(before.revision(), repository.revision());
        assertEquals(
                existingJobs,
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());
        assertEquals(
                existingInputs,
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());
    }

    @Test
    public void testRejectsUnusableReassignmentPreviewsBeforeAdmissionAndRechecksBeforeWriting()
            throws Exception {
        upload(mvc, importBody("sample", document("sample")), "east", false)
                .andExpect(status().isOk());
        var before = store.snapshot();
        var existingJobs =
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        var existingInputs =
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        var selected =
                List.of(
                        new LineageDocumentSelectionParam(
                                "east:sample", before.documents().get("east:sample").hash()));
        String endpoint = "/lineage-service/document-files/reassign";
        mvc.perform(
                        post(endpoint)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        selected,
                                                        "target_line",
                                                        "standard",
                                                        "preview_token",
                                                        "wrong"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post(endpoint)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        List.of(selected.get(0), selected.get(0)),
                                                        "target_line",
                                                        "standard",
                                                        "preview_token",
                                                        "provided"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        for (var selection :
                List.of(
                        List.of(new LineageDocumentSelectionParam("missing", "hash")),
                        List.of(new LineageDocumentSelectionParam("east:sample", "outdated-hash")),
                        selected)) {
            String target = selection.equals(selected) ? "east" : "standard";
            var preview =
                    controller
                            .previewReassignment(
                                    new LineageReassignmentParam(selection, target, null))
                            .getResult();
            assertFalse(preview.canApply());
            mvc.perform(
                            post(endpoint)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            json.writeValueAsString(
                                                    Map.of(
                                                            "documents",
                                                            selection,
                                                            "target_line",
                                                            target,
                                                            "preview_token",
                                                            preview.previewToken()))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        }
        assertSame(before, store.snapshot());
        assertEquals(before.revision(), repository.revision());
        assertEquals(
                existingJobs,
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());
        assertEquals(
                existingInputs,
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());

        var line = com.icbc.val.domain.model.lineage.enums.BusinessLine.STANDARD;
        String token =
                String.valueOf(wire(store.previewReassignment(selected, line)).get("previewToken"));
        store.validateReassignment(selected, line, token);
        // A destination appearing after admission must still stop the actual write.
        upload(mvc, importBody("sample", document("sample")), "standard", false)
                .andExpect(status().isOk());
        var withConflict = store.snapshot();
        existingJobs =
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        existingInputs =
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList();
        assertThrows(
                IllegalArgumentException.class, () -> wire(store.reassign(selected, line, token)));
        assertSame(withConflict, store.snapshot());
        assertEquals(withConflict.revision(), repository.revision());
        String conflictToken =
                String.valueOf(wire(store.previewReassignment(selected, line)).get("previewToken"));
        mvc.perform(
                        post(endpoint)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "documents",
                                                        selected,
                                                        "target_line",
                                                        "standard",
                                                        "preview_token",
                                                        conflictToken))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        assertEquals(
                existingJobs,
                repository.sharedRecords("jobs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());
        assertEquals(
                existingInputs,
                repository.sharedRecords("job-inputs", false, 100).stream()
                        .map(com.icbc.val.domain.model.lineage.LineageSharedRecordDO::id)
                        .toList());
    }
}
