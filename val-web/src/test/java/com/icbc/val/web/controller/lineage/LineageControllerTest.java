package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import org.junit.Assert;
import com.icbc.val.api.lineage.*;
import com.icbc.val.api.lineage.param.*;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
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
import java.io.InputStream;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageControllerTest {
    @Mock private LineageService store;
    @Mock private LineageQueryService queries;
    @Mock private LineageImportJobService jobs;
    @Mock private LineageUploadService uploads;
    @InjectMocks private LineageController controller;
    private MockMvc mvc;

    @Before
    public void setUp() {
        mvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
    }

    @Test
    public void testPagedQueriesBindJsonAndPreserveServiceBoundary() throws Exception {
        for (String route :
                List.of(
                        "nodes",
                        "issues",
                        "table-mappings",
                        "mapping-status",
                        "business-tags",
                        "business-branches",
                        "business-label-evidence",
                        "evidence",
                        "definitions",
                        "document-files")) {
            mvc.perform(
                            post("/lineage-service/" + route)
                                    .contentType("application/json")
                                    .content("{\"q\":\"loan\",\"begNum\":2,\"fetchNum\":10}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0"));
        }
        var capture = ArgumentCaptor.forClass(LineageNodeQueryParam.class);
        verify(queries).nodes(capture.capture());
        Assert.assertEquals("loan", capture.getValue().getQ());
        Assert.assertEquals(2, capture.getValue().getBegNum());
        Assert.assertEquals(10, capture.getValue().getFetchNum());
        verify(queries).issues(any(LineageIssueQueryParam.class));
        verify(queries).tableMappings(any(LineageMappingQueryParam.class));
        verify(queries).mappingStatus(any(LineageMappingQueryParam.class));
        verify(queries).businessTags(any(LineageTagQueryParam.class));
        verify(queries).businessBranches(any(LineageBranchQueryParam.class));
        verify(queries).businessEvidence(any(LineageBusinessEvidenceQueryParam.class));
        verify(queries).evidence(any(LineageEvidenceQueryParam.class));
        verify(queries).definitions(any(LineageDefinitionQueryParam.class));
        verify(store).documents(any(LineageDocumentQueryParam.class));
    }

    @Test
    public void testGraphQueriesKeepDefaultsAndTraceAlias() throws Exception {
        mvc.perform(get("/lineage-service/lines")).andExpect(status().isOk());
        mvc.perform(get("/lineage-service/stats").param("view", "raw")).andExpect(status().isOk());
        mvc.perform(get("/lineage-service/node").param("id", "table:T")).andExpect(status().isOk());
        for (String route : List.of("graph", "trace")) {
            mvc.perform(get("/lineage-service/" + route).param("id", "table:T"))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/lineage-service/impact").param("id", "table:T"))
                .andExpect(status().isOk());
        mvc.perform(get("/lineage-service/associated-tables").param("id", "table:T"))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/table-path")
                                .param("id", "table:A")
                                .param("target", "table:B")
                                .param("direction", "downstream"))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/business-upstream")
                                .param("id", "column:T::ID")
                                .param("tag", "loan"))
                .andExpect(status().isOk());
        mvc.perform(
                        get("/lineage-service/business-lineage")
                                .param("id", "column:T::ID")
                                .param("tag", "loan"))
                .andExpect(status().isOk());
        verify(queries).lines("mapped");
        verify(queries).stats("raw");
        verify(queries).node("table:T", "mapped");
        verify(queries, times(2))
                .graph(
                        "table:T",
                        "both",
                        new LineageTraversalDO(1, 120, false, 1000),
                        "",
                        "mapped");
        verify(queries).impact("table:T", 100, 20000, "mapped");
        verify(queries).associatedTables("table:T", 20000, "mapped");
        verify(queries).tablePath("table:A", "table:B", "downstream", 20000, "", "mapped");
        verify(queries)
                .businessUpstream(
                        "column:T::ID",
                        "loan",
                        new LineageTraversalDO(1, 120, false, 1000),
                        "mapped",
                        "proven");
        verify(queries)
                .businessLineage(
                        "column:T::ID",
                        "loan",
                        "both",
                        new LineageTraversalDO(1, 120, false, 1000),
                        "mapped",
                        "proven");
    }

    @Test
    public void testDocumentsAndJobsDelegateIdentityAndOriginalFlag() throws Exception {
        mvc.perform(get("/lineage-service/document").param("id", "doc").param("original", "true"))
                .andExpect(status().isOk());
        mvc.perform(
                        delete("/lineage-service/documents")
                                .contentType("application/json")
                                .content("{\"ids\":[\"doc\"]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/lineage-service/import-jobs/job-1")).andExpect(status().isOk());
        mvc.perform(get("/lineage-service/import-limits")).andExpect(status().isOk());
        verify(store).document("doc", true);
        verify(store).deleteDocuments(new LineageDocumentIds(List.of("doc")));
        verify(jobs).get("job-1");
        verify(uploads).limits();
    }

    @Test
    public void testUploadCreateScopedOrLegacyAndPreserveFileBytes() throws Exception {
        var scope = new ImportScope("FSIS", "YBT", 7);
        when(store.resolveImportScope("FSIS", "YBT", 7L)).thenReturn(scope);
        mvc.perform(
                        post("/lineage-service/import-sessions")
                                .contentType("application/json")
                                .content("{\"documents\":[{\"filename\":\"a.json\",\"size\":2}]}"))
                .andExpect(status().isCreated());
        mvc.perform(
                        post("/lineage-service/import-sessions")
                                .contentType("application/json")
                                .content(
                                        "{\"application\":\"FSIS\",\"schema\":\"YBT\",\"catalogVersion\":7,\"documents\":[{\"filename\":\"a.json\",\"size\":2}]}"))
                .andExpect(status().isCreated());
        verify(uploads)
                .create(List.of(new LineageUploadFileParam("a.json", 2, 0)), BusinessLine.EAST);
        verify(uploads).createScoped(List.of(new LineageUploadFileParam("a.json", 2, 0)), scope);
        when(uploads.upload(eq("session"), eq(0), any(InputStream.class), eq(2L)))
                .thenAnswer(
                        call -> {
                            Assert.assertArrayEquals(
                                    new byte[] {'{', '}'},
                                    ((InputStream) call.getArgument(2)).readAllBytes());
                            return null;
                        });
        mvc.perform(
                        put("/lineage-service/import-sessions/session/files/0")
                                .contentType("application/octet-stream")
                                .content("{}"))
                .andExpect(status().isOk());
        mvc.perform(get("/lineage-service/import-sessions/session")).andExpect(status().isOk());
        mvc.perform(delete("/lineage-service/import-sessions/session")).andExpect(status().isOk());
        verify(uploads).get("session");
        verify(uploads).cancel("session");
    }

    @Test
    public void testSubmitAllowsEmptyBodyAndPassesConflictDecisions() throws Exception {
        mvc.perform(post("/lineage-service/import-sessions/session/submit"))
                .andExpect(status().isAccepted());
        mvc.perform(
                        post("/lineage-service/import-sessions/session/submit")
                                .contentType("application/json")
                                .content("{}"))
                .andExpect(status().isAccepted());
        mvc.perform(
                        post("/lineage-service/import-sessions/session/submit")
                                .param("dryRun", "true")
                                .contentType("application/json")
                                .content(
                                        "{\"decisions\":[{\"filename\":\"a.json\",\"action\":\"skip\"}]}"))
                .andExpect(status().isAccepted());
        verify(uploads, times(2)).submit("session", false, jobs, List.of());
        verify(uploads)
                .submit(
                        "session",
                        true,
                        jobs,
                        List.of(
                                new LineageImportDecisionParam(
                                        "a.json", "skip", null, null, null)));
    }

    @Test
    public void testReassignmentSelectsScopedOrLegacySubmission() throws Exception {
        var documents = List.of(new LineageDocumentSelectionParam("doc", "hash"));
        var scope = new ImportScope("FSIS", "YBT", 7);
        when(store.resolveImportScope("FSIS", "YBT", 7L)).thenReturn(scope);
        when(jobs.submitReassignment(documents, BusinessLine.YBT, "token"))
                .thenReturn("legacy-job");
        when(jobs.submitScopedReassignment(documents, scope, "token")).thenReturn("scoped-job");
        String legacy =
                "{\"documents\":[{\"datasetId\":\"doc\",\"hash\":\"hash\"}],\"targetLine\":\"ybt\",\"previewToken\":\"token\"}";
        String scoped =
                "{\"documents\":[{\"datasetId\":\"doc\",\"hash\":\"hash\"}],\"application\":\"FSIS\",\"schema\":\"YBT\",\"catalogVersion\":7,\"previewToken\":\"token\"}";
        for (String content : List.of(legacy, scoped)) {
            mvc.perform(
                            post("/lineage-service/document-files/reassign/preview")
                                    .contentType("application/json")
                                    .content(content))
                    .andExpect(status().isOk());
            mvc.perform(
                            post("/lineage-service/document-files/reassign")
                                    .contentType("application/json")
                                    .content(content))
                    .andExpect(status().isAccepted())
                    .andExpect(
                            jsonPath("$.result.id")
                                    .value(content.equals(legacy) ? "legacy-job" : "scoped-job"));
        }
        verify(store).previewReassignment(documents, BusinessLine.YBT);
        verify(store).previewScopedReassignment(documents, scope);
        verify(jobs).submitReassignment(documents, BusinessLine.YBT, "token");
        verify(jobs).submitScopedReassignment(documents, scope, "token");
    }

    @Test
    public void testReassignmentMissingScopeDoesNotSubmit() throws Exception {
        for (String endpoint : List.of("preview", "submit")) {
            String route = "preview".equals(endpoint) ? "/preview" : "";
            mvc.perform(
                            post("/lineage-service/document-files/reassign" + route)
                                    .contentType("application/json")
                                    .content(
                                            "{\"documents\":[{\"datasetId\":\"doc\",\"hash\":\"hash\"}],\"previewToken\":\"token\"}"))
                    .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.not("0")));
        }
        verifyZeroInteractions(jobs);
    }
}
