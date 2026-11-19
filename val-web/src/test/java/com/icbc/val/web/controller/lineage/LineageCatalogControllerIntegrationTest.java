package com.icbc.val.web.controller.lineage;

import org.junit.Test;

import org.springframework.http.MediaType;

import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;

import static org.junit.Assert.assertSame;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class LineageCatalogControllerIntegrationTest extends LineageControllerFixture {
    @Test
    public void testServesDqcDirectoryAndRequiresScopeForEveryImportEntry() throws Exception {
        var metadata =
                new com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog(
                        true,
                        List.of(
                                new com.icbc.val.domain.model.lineage.catalog.DqcTable(
                                        "1", "APP", "db@S", "B", "目标表", "1", "Y")),
                        List.of(
                                new com.icbc.val.domain.model.lineage.catalog.DqcColumn(
                                        "1", "1", "X", "目标字段", "1")));
        org.springframework.test.util.ReflectionTestUtils.setField(
                store,
                "dqcRepository",
                (com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository)
                        () -> metadata);
        mvc.perform(get("/lineage-service/catalogs/metadata"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.enabled").value(true));
        int beforeApplications = catalogCount();
        mvc.perform(get("/lineage-service/catalogs/applications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.result[0]").value("APP"));
        assertEquals(beforeApplications, catalogCount());
        mvc.perform(get("/lineage-service/catalogs/metadata"))
                .andExpect(jsonPath("$.result.applications").isEmpty());
        var preview =
                mvc.perform(post("/lineage-service/catalogs/metadata/preview"))
                        .andExpect(status().isOk())
                        .andReturn();
        String token =
                json.readTree(preview.getResponse().getContentAsString())
                        .path("result")
                        .path("previewToken")
                        .asText();
        mvc.perform(
                        post("/lineage-service/catalogs/metadata/publish")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("preview_token", token))))
                .andExpect(status().isOk());
        long version = store.metadata().version();
        mvc.perform(get("/lineage-service/catalogs/metadata"))
                .andExpect(jsonPath("$.result.applications.APP[0]").value("S"));
        String noScope = importBody("scope", document("scope"));
        upload(mvc, noScope, "east", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        var body = json.readTree(noScope);
        ((com.fasterxml.jackson.databind.node.ObjectNode) body)
                .put("application", "APP")
                .put("catalog_version", version);
        upload(mvc, body.toString(), "east", true).andExpect(status().isOk());
        upload(mvc, body.toString(), "east", false).andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/nodes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("q", "目标字段"),
                                                        Map.entry("kind", "column"),
                                                        Map.entry("view", "raw")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.list[0].application").value("APP"))
                .andExpect(jsonPath("$.result.list[0].metadataSource").value("dqc"));
        var unmatched =
                json.readTree(
                        importBody(
                                "unmatched",
                                document("unmatched")
                                        .replace("S.B::X", "NEW_DATA.B::X")
                                        .replace("S.A::X", "S.A::*")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) unmatched)
                .put("application", "APP")
                .put("catalog_version", version);
        upload(mvc, unmatched.toString(), "east", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.result.changed").value(1));
        upload(mvc, unmatched.toString(), "east", false).andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/nodes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("q", "NEW_DATA.B::X"),
                                                        Map.entry("kind", "column"),
                                                        Map.entry("view", "raw")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.list[0].application").value("APP"))
                .andExpect(jsonPath("$.result.list[0].nameStatus").value("unmatched"))
                .andExpect(jsonPath("$.result.list[0].chineseName").value(""));
        mvc.perform(
                        post("/lineage-service/nodes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("q", "S.A::*"),
                                                        Map.entry("kind", "column"),
                                                        Map.entry("view", "raw")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.list[0].qualifiedName").value("S.A::*"))
                .andExpect(jsonPath("$.result.list[0].nameStatus").value("unmatched"));
        var job =
                upload(mvc, body.toString(), "east", false).andExpect(status().isOk()).andReturn();
        await(
                json.readTree(job.getResponse().getContentAsString())
                        .path("result")
                        .path("id")
                        .asText());
        var manifest =
                Map.of(
                        "documents",
                        List.of(Map.of("filename", "upload.json", "size", 10, "last_modified", 0)),
                        "application",
                        "APP",
                        "catalog_version",
                        version);
        mvc.perform(
                        post("/lineage-service/import-sessions")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(manifest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.result.application").value("APP"))
                .andExpect(jsonPath("$.result.schema").value(""))
                .andExpect(jsonPath("$.result.catalogVersion").value(version));
    }

    @Test
    public void testCatalogMaintenanceRequiresReviewAndKeepsCurrentVersion() throws Exception {
        mvc.perform(get("/lineage-service/catalogs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value(0));
        Map<String, Object> patch =
                Map.of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.A", "target", "S.B")));
        var preview =
                mvc.perform(
                                post("/lineage-service/catalogs/preview")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(json.writeValueAsString(patch)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.result.diff.mappings.added").value(1))
                        .andReturn();
        String token =
                json.readTree(preview.getResponse().getContentAsString())
                        .path("result")
                        .path("previewToken")
                        .asText();
        mvc.perform(
                        post("/lineage-service/catalogs/publish")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of("patch", patch, "preview_token", "bad"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/catalogs/publish")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of("patch", patch, "preview_token", token))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value(1));
        mvc.perform(
                        post("/lineage-service/table-mappings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.page.totalNum").value(1));
        assertEquals(1, catalogCount());
    }

    @Test
    public void testRequiresExplicitCatalogPatchAndToken() throws Exception {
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
        var before = store.snapshot();
        for (String body :
                List.of(
                        "{}",
                        "{\"patch\":null,\"preview_token\":\"provided\"}",
                        "{\"patch\":{}}",
                        "{\"patch\":{},\"preview_token\":\" \"}")) {
            mvc.perform(
                            post("/lineage-service/catalogs/publish")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        }
        assertSame(before, store.snapshot());
        assertEquals(before.revision(), repository.revision());
        assertEquals(1, catalogCount());
    }

    @Test
    public void testRemovedHistoryAndRollbackRoutesAreUnavailable() throws Exception {
        for (String path :
                List.of(
                        "/lineage-service/catalogs/history",
                        "/lineage-service/catalogs/rollback/preview",
                        "/lineage-service/catalogs/metadata/rollback/preview")) {
            mvc.perform(get(path).param("version", "0")).andExpect(status().isNotFound());
        }
        for (String path :
                List.of(
                        "/lineage-service/catalogs/rollback",
                        "/lineage-service/catalogs/metadata/rollback")) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isNotFound());
        }
    }

    private int catalogCount() throws Exception {
        try (var connection = dataSource.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT count(*) FROM catalog_releases")) {
            org.junit.Assert.assertTrue(rows.next());
            return rows.getInt(1);
        }
    }
}
