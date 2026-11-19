package com.icbc.val.web.controller.lineage;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.web.exception.LineageExceptionHandler;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageCatalogControllerTest {
    @Mock private LineageService store;
    @InjectMocks private LineageCatalogController controller;
    private MockMvc mvc;

    @Before
    public void setUp() {
        mvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
    }

    @Test
    public void testQueriesReturnApplicationsAndReadCurrentMetadata() throws Exception {
        when(store.applications()).thenReturn(List.of("FSIS", "CORE"));
        mvc.perform(get("/lineage-service/catalogs/applications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result[0]").value("FSIS"))
                .andExpect(jsonPath("$.result[1]").value("CORE"));
        mvc.perform(get("/lineage-service/catalogs/metadata")).andExpect(status().isOk());
        mvc.perform(get("/lineage-service/catalogs")).andExpect(status().isOk());
        verify(store).metadata();
        verify(store).catalogs();
    }

    @Test
    public void testPublicationsForwardPatchAndPreviewToken() throws Exception {
        mvc.perform(post("/lineage-service/catalogs/metadata/preview")).andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/catalogs/metadata/publish")
                                .contentType("application/json")
                                .content("{\"previewToken\":\"metadata-token\"}"))
                .andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/catalogs/preview")
                                .contentType("application/json")
                                .content("{\"format_version\":1,\"mappings\":[]}"))
                .andExpect(status().isOk());
        mvc.perform(
                        post("/lineage-service/catalogs/publish")
                                .contentType("application/json")
                                .content(
                                        "{\"patch\":{\"format_version\":1,\"mappings\":[]},\"previewToken\":\"catalog-token\"}"))
                .andExpect(status().isOk());
        verify(store).previewMetadata();
        verify(store).publishMetadata("metadata-token");
        verify(store).previewCatalog(Map.of("format_version", 1, "mappings", List.of()));
        verify(store)
                .publishCatalog(
                        Map.of("format_version", 1, "mappings", List.of()), "catalog-token");
    }

    @Test
    public void testMissingPreviewTokenDoesNotPublish() throws Exception {
        mvc.perform(
                        post("/lineage-service/catalogs/metadata/publish")
                                .contentType("application/json")
                                .content("{}"))
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        mvc.perform(
                        post("/lineage-service/catalogs/publish")
                                .contentType("application/json")
                                .content("{\"patch\":{}}"))
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        verifyZeroInteractions(store);
    }
}
