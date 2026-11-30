package com.icbc.val.web.controller.lineage;

import com.icbc.val.app.api.impl.lineage.LineageImportJobServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageQueryServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageUploadServiceImpl;

import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;

import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.icbc.val.web.exception.LineageExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;

import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

import static org.junit.Assert.assertTrue;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

abstract class LineageControllerFixture {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    protected ObjectMapper json;
    protected LineageServiceImpl store;
    protected LineageRepositoryImpl repository;
    protected LineageImportJobServiceImpl jobs;
    protected LineageUploadServiceImpl uploads;
    protected LineageController controller;
    protected MockMvc mvc;
    protected SQLiteDataSource dataSource;

    @Before
    public void setUp() throws Exception {
        json = new ObjectMapper().findAndRegisterModules();
        Path database = temporary.newFile("web.sqlite3").toPath();
        dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        dataSource, "sqlite", "", json);
        LineageDocumentConverter adapter =
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator());
        store =
                new LineageServiceImpl(
                        repository,
                        adapter,
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        jobs = new LineageImportJobServiceImpl(store, new com.icbc.val.web.audit.context.LineageRequestActor());
        uploads = new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs);
        controller =
                new LineageController(store, jobs, uploads, new LineageQueryServiceImpl(store));
        mvc =
                MockMvcBuilders.standaloneSetup(
                                controller,
                                new LineageCatalogController(store),
                                new AssetLineageController(
                                        new com.icbc.val.app.api.impl.lineage
                                                .AssetLineageQueryServiceImpl(
                                                store, new LineageQueryServiceImpl(store))))
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
    }

    @After
    public void tearDown() {
        uploads.close();
        jobs.close();
        store.close();
    }

    protected org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
            queryRequest(String url) throws Exception {
        var uri = org.springframework.web.util.UriComponentsBuilder.fromUriString(url).build();
        String path = uri.getPath();
        java.util.Set<String> pages =
                java.util.Set.of(
                        "/asset-lineage/business-tags",
                        "/asset-lineage/resolve",
                        "/asset-lineage/summary",
                        "/business-branches",
                        "/business-label-evidence",
                        "/business-tags",
                        "/definitions",
                        "/document-files",
                        "/evidence",
                        "/issues",
                        "/mapping-status",
                        "/nodes",
                        "/table-mappings");
        if (!pages.contains(path.substring("/lineage-service".length()))) {
            return get(url);
        }
        var body = json.createObjectNode();
        uri.getQueryParams().forEach((key, values) -> body.put(key, values.get(0)));
        return post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
    }

    protected void ok(String path) throws Exception {
        MvcResult result = mvc.perform(queryRequest(path)).andReturn();
        assertEquals(
                result.getResponse().getContentAsString(), 200, result.getResponse().getStatus());
        var body = json.readTree(result.getResponse().getContentAsString());
        assertEquals("0", body.path("code").asText());
        assertTrue(body.has("msg"));
        assertTrue(body.has("result"));
    }

    protected void await(String id) throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            String status = String.valueOf(wire(jobs.get(id)).get("status"));
            if ("succeeded".equals(status) || "failed".equals(status)) {
                assertEquals("succeeded", status);
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("job did not finish");
    }

    /** Exercise the retained HTTP upload flow and return its actual task-status response. */
    protected org.springframework.test.web.servlet.ResultActions upload(
            org.springframework.test.web.servlet.MockMvc http,
            String body,
            String line,
            boolean dryRun)
            throws Exception {
        var input = json.readTree(body);
        var manifest = json.createObjectNode();
        var documents = manifest.putArray("documents");
        var contents = new java.util.ArrayList<byte[]>();
        var decisions = json.createArrayNode();
        for (var item : input.path("documents")) {
            var content = item.get("content");
            byte[] bytes =
                    (content.isTextual() ? content.asText() : content.toString())
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            contents.add(bytes);
            documents
                    .addObject()
                    .put("filename", item.path("filename").asText())
                    .put("size", bytes.length);
            if (item.hasNonNull("decision")) {
                var decision =
                        (com.fasterxml.jackson.databind.node.ObjectNode)
                                item.get("decision").deepCopy();
                decision.put("filename", item.path("filename").asText());
                decisions.add(decision);
            }
        }
        for (String key :
                java.util.List.of("application", "schema", "catalogVersion", "catalog_version")) {
            if (input.has(key)) {
                manifest.set(key, input.get(key));
            }
        }
        var created =
                http.perform(
                        post("/lineage-service/import-sessions")
                                .param("line", line)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(manifest.toString()));
        var creation = created.andReturn();
        if (creation.getResponse().getStatus() != 201) {
            return created;
        }
        String id =
                json.readTree(creation.getResponse().getContentAsString())
                        .at("/result/id")
                        .asText();
        for (int index = 0; index < contents.size(); index++) {
            http.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                                            "/lineage-service/import-sessions/"
                                                    + id
                                                    + "/files/"
                                                    + index)
                                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                                    .content(contents.get(index)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0"));
        }
        var choices = json.createObjectNode();
        choices.set("decisions", decisions);
        var submitted =
                http.perform(
                        post("/lineage-service/import-sessions/" + id + "/submit")
                                .param("dryRun", Boolean.toString(dryRun))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(choices.toString()));
        var submission = submitted.andReturn();
        if (submission.getResponse().getStatus() != 202) {
            return submitted;
        }
        String jobId =
                json.readTree(submission.getResponse().getContentAsString())
                        .at("/result/id")
                        .asText();
        return awaitUpload(http, jobId);
    }

    private org.springframework.test.web.servlet.ResultActions awaitUpload(
            org.springframework.test.web.servlet.MockMvc http,
            String jobId) throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            var result = http.perform(get("/lineage-service/import-jobs/" + jobId));
            String state =
                    json.readTree(result.andReturn().getResponse().getContentAsString())
                            .at("/result/status")
                            .asText();
            if ("succeeded".equals(state) || "failed".equals(state)) {
                return result;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Upload task did not finish");
    }

    protected String importBody(String name, String content) throws Exception {
        return json.writeValueAsString(
                Map.of(
                        "documents",
                        List.of(
                                Map.of(
                                        "filename",
                                        name + ".json",
                                        "content",
                                        json.readTree(content)))));
    }

    protected String document(String id) {
        return "{\"schema_version\":\"1.0\",\"dataset_id\":\""
                + id
                + "\",\"script_name\":\"sample.sql\",\"derivations\":[{\"target\":\"S.B::X\","
                + "\"sources\":[{\"kind\":\"column\",\"ref\":\"S.A::X\",\"path\":\"p\"}],"
                + "\"transform_logic\":{\"p\":{\"expression\":\"A.X\",\"sql_fragment\":\"SELECT X FROM S.A\","
                + "\"YWGSBM\":\"'单位贷款' AS YWGSBM\"}}}]}";
    }

    protected String issueDocument() {
        return "{\"schema_version\":\"1.0\",\"dataset_id\":\"issue\","
                + "\"script_name\":\"issue.sql\",\"derivations\":[{\"target\":\"S.ISSUE::X\","
                + "\"sources\":[],\"transform_logic\":{\"p\":{\"expression\":\"1\"}}}]}";
    }

    /** Compare the HTTP representation, including numeric JSON types, with the legacy assertions. */
    protected static java.util.Map<String, Object> wire(Object value) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            return mapper.readValue(
                    mapper.writeValueAsBytes(value),
                    new com.fasterxml.jackson.core.type.TypeReference<
                            java.util.Map<String, Object>>() {});
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }
}
