package com.icbc.val.web.controller.lineage;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.api.lineage.param.LineageReassignmentParam;
import com.icbc.val.web.audit.context.AuditRequestAttributes;
import com.icbc.val.web.audit.context.LineageRequestActor;
import com.icbc.val.web.exception.LineageExceptionHandler;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;
import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

public class LineageImportHistoryControllerTest extends LineageControllerFixture {
    private static final String ROOT = "/lineage-service/import-history";

    private MockMvc session(String id, String name) {
        return MockMvcBuilders.standaloneSetup(controller, new LineageImportHistoryController(repository.importHistory(), json))
                .defaultRequest(get("/").requestAttr(AuditRequestAttributes.OPERATOR_ID, id)
                        .requestAttr(AuditRequestAttributes.OPERATOR_NAME, name).header("operatorId", "spoofed"))
                .setControllerAdvice(new LineageExceptionHandler()).build();
    }

    @Test
    public void testImportDownloadRepeatAndCorrectAcrossLoginSessions() throws Exception {
        var alice = session("A001", "甲");
        var bob = session("B002", "乙");
        String content = document("sample");
        String body = importBody("sample", content);
        upload(alice, body, "east", true).andExpect(jsonPath("$.result.status").value("succeeded"));
        alice.perform(get(ROOT)).andExpect(jsonPath("$.result.total").value(0));
        var result = upload(alice, body, "east", false).andExpect(jsonPath("$.result.status").value("succeeded")).andReturn();
        String batch = json.readTree(result.getResponse().getContentAsByteArray()).at("/result/id").asText();
        String details = ROOT + "/" + batch;
        upload(bob, body, "east", false).andExpect(jsonPath("$.result.status").value("succeeded"));
        bob.perform(get(ROOT)).andExpect(jsonPath("$.result.total").value(2)).andExpect(jsonPath("$.result.rows[0].actor").value("乙"))
                .andExpect(jsonPath("$.result.rows[1].actor").value("甲"));
        bob.perform(get(details + "/documents")).andExpect(jsonPath("$.result.documents[0].shared").value(true));
        String hash = store.snapshot().documents().get("east:sample").hash();
        var selected = List.of(new LineageDocumentSelectionParam("east:sample", hash));
        var preview = controller.previewReassignment(new LineageReassignmentParam(selected, "standard", "")).getResult();
        String request = json.writeValueAsString(Map.of("documents", selected, "target_line", "standard", "preview_token", preview.previewToken()));
        var move = bob.perform(post("/lineage-service/document-files/reassign").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isAccepted()).andReturn();
        await(json.readTree(move.getResponse().getContentAsByteArray()).at("/result/id").asText());
        alice.perform(get(details + "/files")).andExpect(jsonPath("$.result.rows[0].corrected_by").value("乙"))
                .andExpect(jsonPath("$.result.rows[0].doc").value("standard:sample"));
        byte[] original = json.readTree(content).toString().getBytes(StandardCharsets.UTF_8);
        alice.perform(get(details + "/file/0")).andExpect(content().bytes(original));
        var zipped = alice.perform(post(details + "/zip").param("items", "[0]" )).andExpect(status().isOk()).andReturn();
        try (var archive = new ZipInputStream(new ByteArrayInputStream(zipped.getResponse().getContentAsByteArray()))) {
            assertEquals("sample.json", archive.getNextEntry().getName());
            assertArrayEquals(original, archive.readAllBytes());
        }
        alice.perform(get(details + "/file/99")).andExpect(status().isNotFound());
        alice.perform(get(details + "/zip").param("q", "missing")).andExpect(status().isNotFound());
        for (String invalid : List.of("[]", "true", "[1.2]", "[-1]", "{}{}", "[")) {
            var response = alice.perform(post(details + "/zip").param("items", invalid)).andReturn().getResponse();
            assertNotEquals("application/zip", response.getContentType());
            assertTrue(response.getStatus() == 400 || !"0".equals(json.readTree(response.getContentAsByteArray()).path("code").asText()));
        }
        assertEquals("未记录", new LineageRequestActor().current());
    }
}
