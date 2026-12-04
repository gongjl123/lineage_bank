package com.icbc.val.web.controller.lineage;

import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory;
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
    public void testPostedBatchSearchBindsPagingTimeAndActor() throws Exception {
        // given 仓储仅为第二页的北京时间及姓名条件返回匹配记录
        var history = org.mockito.Mockito.mock(LineageImportHistory.class);
        var filter = new LineageImportHistory.BatchFilter(0L, 1000L, "A", "B", "failed", "张");
        org.mockito.Mockito.when(history.batches(new LineageImportHistory.Window(2, 10), filter))
                .thenReturn(Map.of("total", 11, "rows", List.of(Map.of("actor", "张明"))));
        var client = MockMvcBuilders.standaloneSetup(new LineageImportHistoryController(history, json)).build();
        var body = Map.of("begNum", 2, "fetchNum", 10, "improtTimeStart", "1970-01-01 08:00:00",
                "improtTimeEnd", "1970-01-01 08:00:00", "importUser", "张", "importApplication", "A",
                "currentApplication", "B", "status", "failed");
        // when 通过 POST 提交内网格式的组合查询条件
        var result = client.perform(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
        // then 分页和全部条件生效并返回批次导入人
        result.andExpect(status().isOk()).andExpect(jsonPath("$.result.total").value(11))
                .andExpect(jsonPath("$.result.rows[0].actor").value("张明"));
    }

    @Test
    public void testBatchListBindsOptionalFilters() throws Exception {
        // given 仓储只为指定日期、导入应用、当前归属和批次状态返回记录
        var history = org.mockito.Mockito.mock(LineageImportHistory.class);
        var filter = new LineageImportHistory.BatchFilter(100L, 200L, "A", "B", "succeeded");
        var window = new LineageImportHistory.Window(2, 10);
        org.mockito.Mockito.when(history.batches(window, filter)).thenReturn(Map.of("total", 11, "rows", List.of(Map.of("id", "match"))));
        var client = MockMvcBuilders.standaloneSetup(new LineageImportHistoryController(history, json)).build();
        // when 客户端按五个条件查询第二页
        var result = client.perform(get(ROOT).param("page", "2").param("pageSize", "10")
                .param("submittedFrom", "100").param("submittedBefore", "200").param("importApplication", "A")
                .param("currentApplication", "B").param("status", "succeeded"));
        // then 请求参数传入仓储且返回筛选后的总数和行
        result.andExpect(status().isOk()).andExpect(jsonPath("$.result.total").value(11))
                .andExpect(jsonPath("$.result.rows[0].id").value("match"));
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
