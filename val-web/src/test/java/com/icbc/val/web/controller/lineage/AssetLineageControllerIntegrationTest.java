package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import org.junit.Test;

import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class AssetLineageControllerIntegrationTest extends LineageControllerFixture {
    @Test
    public void testAssetEndpointsAcceptTableOnlyAndReturnExplicitResolutionAndTypedData()
            throws Exception {
        mvc.perform(
                        post("/lineage-service/asset-lineage/resolve")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.ofEntries())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/asset-lineage/resolve")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(Map.entry("tableEnName", " ")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/asset-lineage/resolve")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(Map.entry("tableEnName", "ABSENT")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.result.status").value("not_found"));
        try (var stream = getClass().getResourceAsStream("/business-scope.json")) {
            store.importFiles(
                    List.of(
                            new com.icbc.val.domain.model.lineage.ImportFile(
                                    com.icbc.val.domain.model.lineage.enums.BusinessLine.EAST,
                                    "asset.json",
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
        mvc.perform(
                        post("/lineage-service/asset-lineage/resolve")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("tableEnName", "ORG"),
                                                        Map.entry("belongApp", " "),
                                                        Map.entry("dbSchema", "")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("unique"))
                .andExpect(jsonPath("$.result.selected.qualifiedName").value("S.ORG"));
        mvc.perform(
                        post("/lineage-service/asset-lineage/summary")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("tableEnName", "ORG"),
                                                        Map.entry("dbSchema", "S")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.resolution.status").value("unique"))
                .andExpect(jsonPath("$.result.data.hasLineage").value(true));
        mvc.perform(
                        get("/lineage-service/asset-lineage/graph")
                                .param("tableEnName", "ORG")
                                .param("fieldName", "X"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.data.root").value("column:S.ORG::X"));
        mvc.perform(
                        post("/lineage-service/asset-lineage/business-tags")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("tableEnName", "ORG"),
                                                        Map.entry("fieldName", "X")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.data.page.totalNum").value(3));
        mvc.perform(
                        get("/lineage-service/asset-lineage/business-lineage")
                                .param("tableEnName", "ORG")
                                .param("fieldName", "X")
                                .param("tag", "保函"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.data.businessTag").value("保函"));
        mvc.perform(
                        post("/lineage-service/asset-lineage/summary")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.ofEntries(
                                                        Map.entry("tableEnName", "ORG"),
                                                        Map.entry("belongApp", "OTHER")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.resolution.status").value("not_found"))
                .andExpect(jsonPath("$.result.data").doesNotExist());
    }
}
