package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import org.junit.Assert;
import com.icbc.val.api.lineage.AssetLineageQueryService;
import com.icbc.val.api.lineage.dto.AssetLineageResultDTO;
import com.icbc.val.api.lineage.param.AssetLineagePageParam;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.api.lineage.param.AssetLineageTagQueryParam;
import com.icbc.val.web.exception.LineageExceptionHandler;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageControllerTest {
    @Mock private AssetLineageQueryService queries;
    @InjectMocks private AssetLineageController controller;
    private MockMvc mvc;

    @Before
    public void setUp() {
        mvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
    }

    @Test
    public void testUpstreamTableListContract() throws Exception {
        var result = new com.icbc.val.api.lineage.dto.AssetUpstreamTablesDTO(2, java.util.List.of("S.RAW"), false);
        when(queries.upstreamTables("FSIS", "ROOT", 20000)).thenReturn(result);
        mvc.perform(get("/lineage-service/asset-lineage/upstream-tables").param("belongApp", "FSIS").param("tableEnName", "ROOT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.matchedTableCount").value(2))
                .andExpect(jsonPath("$.result.upstreamTables[0]").value("S.RAW"))
                .andExpect(jsonPath("$.result.truncated").value(false));
        mvc.perform(get("/lineage-service/asset-lineage/upstream-tables").param("tableEnName", "ROOT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LINEAGE_INVALID_REQUEST"));
    }

    @Test
    public void testSummaryPreservesIdentityAndCandidatePage() throws Exception {
        when(queries.summary(any(AssetLineagePageParam.class)))
                .thenReturn(new AssetLineageResultDTO<>(null, null));
        mvc.perform(
                        post("/lineage-service/asset-lineage/summary")
                                .contentType("application/json")
                                .content(
                                        "{\"tableEnName\":\"T\",\"belongApp\":\"FSIS\",\"dbSchema\":\"YBT\",\"nodeId\":\"table:T\",\"begNum\":2,\"fetchNum\":50}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
        var capture = ArgumentCaptor.forClass(AssetLineagePageParam.class);
        verify(queries).summary(capture.capture());
        Assert.assertEquals("T", capture.getValue().getTableEnName());
        Assert.assertEquals("FSIS", capture.getValue().getBelongApp());
        Assert.assertEquals("YBT", capture.getValue().getDbSchema());
        Assert.assertEquals("table:T", capture.getValue().getNodeId());
        Assert.assertEquals(2, capture.getValue().getBegNum());
        Assert.assertEquals(50, capture.getValue().getFetchNum());
    }

    @Test
    public void testResolveAndTagsAcceptJsonAndUseOwnServiceMethods() throws Exception {
        mvc.perform(
                        post("/lineage-service/asset-lineage/resolve")
                                .contentType("application/json")
                                .content("{\"tableEnName\":\"T\"}"))
                .andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/asset-lineage/business-tags")
                                .contentType("application/json")
                                .content("{\"tableEnName\":\"T\",\"fieldName\":\"ID\"}"))
                .andExpect(status().isOk());
        verify(queries).resolve(any(AssetLineagePageParam.class));
        verify(queries).businessTags(any(AssetLineageTagQueryParam.class));
    }

    @Test
    public void testGraphsApplyHttpDefaultsAndPreserveExplicitOptions() throws Exception {
        mvc.perform(get("/lineage-service/asset-lineage/graph").param("tableEnName", "T"))
                .andExpect(status().isOk());
        verify(queries)
                .graph(
                        new AssetLineageTableParam("T", "", "", "", "mapped"),
                        "",
                        "both",
                        new LineageTraversalDO(1, 120, false, 1000));
        mvc.perform(
                        get("/lineage-service/asset-lineage/business-lineage")
                                .param("tableEnName", "T")
                                .param("belongApp", "FSIS")
                                .param("dbSchema", "YBT")
                                .param("nodeId", "table:T")
                                .param("view", "raw")
                                .param("fieldName", "ID")
                                .param("tag", "loan")
                                .param("direction", "both")
                                .param("depth", "3")
                                .param("maxNodes", "70")
                                .param("maxEdges", "200")
                                .param("includeConstants", "true")
                                .param("scopeMode", "legacy"))
                .andExpect(status().isOk());
        verify(queries)
                .businessLineage(
                        new AssetLineageTableParam("T", "FSIS", "YBT", "table:T", "raw"),
                        "ID",
                        "loan",
                        "both",
                        new LineageTraversalDO(3, 70, true, 200),
                        "legacy");
    }

    @Test
    public void testInvalidIdentityDoesNotCallServiceOrExposeOldPrefix() throws Exception {
        mvc.perform(
                        post("/lineage-service/asset-lineage/summary")
                                .contentType("application/json")
                                .content("{}"))
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(get("/api/lineage/asset-lineage/graph").param("tableEnName", "T"))
                .andExpect(status().isNotFound());
        verifyZeroInteractions(queries);
    }
}
