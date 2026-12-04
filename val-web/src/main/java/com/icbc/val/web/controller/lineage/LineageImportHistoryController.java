package com.icbc.val.web.controller.lineage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.param.LineageImportHistoryQueryParam;
import com.icbc.val.common.PlainResult;
import com.icbc.val.domain.model.audit.AuditEventType;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.BatchFilter;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Original;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Window;
import com.icbc.val.web.audit.annotation.OperationAudit;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/lineage-service/import-history")
public class LineageImportHistoryController {
    private final LineageImportHistory history;
    private final ObjectMapper json;

    public LineageImportHistoryController(LineageImportHistory history, ObjectMapper json) {
        this.history = history;
        this.json = json;
    }

    @GetMapping
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_BATCH_QUERY",
            functionName = "查询导入批次列表",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-import-history",
            targetName = "导入批次列表")
    public PlainResult<?> batches(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long submittedFrom, @RequestParam(required = false) Long submittedBefore,
            @RequestParam(required = false) String importApplication, @RequestParam(required = false) String currentApplication,
            @RequestParam(required = false) String status) {
        var filter = new BatchFilter(submittedFrom, submittedBefore, importApplication, currentApplication, status);
        return PlainResult.buildSuccessResult("success", history.batches(new Window(page, pageSize), filter));
    }

    @PostMapping
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_BATCH_SEARCH",
            functionName = "筛选导入批次列表",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-import-history",
            targetName = "导入批次列表")
    public PlainResult<?> searchBatches(@RequestBody LineageImportHistoryQueryParam param) {
        var page = new Window(param.getBegNum(), param.getFetchNum());
        return PlainResult.buildSuccessResult("success", history.batches(page, param.toBatchFilter()));
    }

    @GetMapping("/{batch}/files")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_FILE_QUERY",
            functionName = "查询批次文件明细",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "#batch",
            targetName = "导入批次")
    public PlainResult<?> files(@PathVariable String batch, @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return PlainResult.buildSuccessResult("success", history.files(batch, q, new Window(page, pageSize)));
    }

    @GetMapping("/{batch}/documents")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_DOCUMENT_QUERY",
            functionName = "查询批次关联文档",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "#batch",
            targetName = "导入批次")
    public PlainResult<?> documents(@PathVariable String batch) {
        return PlainResult.buildSuccessResult("success", Map.of("documents", history.documents(batch)));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public void missing() {}

    @GetMapping("/{batch}/file/{item}")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_FILE_DOWNLOAD",
            functionName = "下载单个导入原件",
            eventType = AuditEventType.DOWNLOAD,
            targetType = "LINEAGE",
            targetId = "#batch",
            targetName = "#item")
    public void file(@PathVariable String batch, @PathVariable int item, HttpServletResponse response) throws IOException {
        Original original = history.originals(batch, "", item).stream().findFirst().orElseThrow();
        String name = safeName(original.name());
        attachment(response, name.substring(name.lastIndexOf('/') + 1), "application/octet-stream");
        response.setContentLengthLong(original.size());
        history.copy(original, response.getOutputStream());
    }

    @RequestMapping(value = "/{batch}/zip", method = {RequestMethod.GET, RequestMethod.POST})
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPORT_HISTORY_ZIP_DOWNLOAD",
            functionName = "打包下载导入原件",
            eventType = AuditEventType.DOWNLOAD,
            targetType = "LINEAGE",
            targetId = "#batch",
            targetName = "导入批次")
    public void zip(@PathVariable String batch, @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String items, HttpServletResponse response) throws IOException {
        Set<Integer> selected = selection(items);
        List<Original> entries = history.originals(batch, q, null).stream()
                .filter(entry -> selected.isEmpty() || selected.contains(entry.item())).toList();
        if (entries.isEmpty()) {
            throw new NoSuchElementException("没有可下载的原件");
        }
        attachment(response, "导入原件-" + batch.substring(0, Math.min(8, batch.length())) + ".zip", "application/zip");
        Set<String> used = new HashSet<>();
        try (ZipOutputStream archive = new ZipOutputStream(response.getOutputStream(), StandardCharsets.UTF_8)) {
            for (Original entry : entries) {
                archive.putNextEntry(new ZipEntry(uniqueName(entry.name(), used)));
                history.copy(entry, archive);
                archive.closeEntry();
            }
        }
    }

    private Set<Integer> selection(String items) {
        if (items == null) {
            return Set.of();
        }
        if (items.length() > 100000) {
            throw new IllegalArgumentException("下载选择过大");
        }
        try {
            var nodes = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(items);
            if (!nodes.isArray() || nodes.isEmpty() || nodes.size() > 5000) {
                throw new IllegalArgumentException("请选择需要下载的文件");
            }
            Set<Integer> selected = new HashSet<>();
            for (var node : nodes) {
                if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
                    throw new IllegalArgumentException("文件序号无效");
                }
                selected.add(node.intValue());
            }
            return selected;
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("下载选择格式无效", failure);
        }
    }

    private static void attachment(HttpServletResponse response, String name, String type) {
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(type);
    }

    private static String safeName(String name) {
        List<String> parts = new ArrayList<>();
        for (String part : name.replace('\\', '/').split("/")) {
            String safe = part.replaceAll("[\\p{Cntrl}<>:\"|?*]", "_").replaceAll("[. ]+$", "");
            if (!safe.isEmpty()) {
                parts.add(safe);
            }
        }
        return parts.isEmpty() ? "original" : String.join("/", parts);
    }

    private static String uniqueName(String name, Set<String> used) {
        String safe = safeName(name);
        int extension = safe.lastIndexOf('.');
        if (extension <= safe.lastIndexOf('/') + 1) {
            extension = safe.length();
        }
        String candidate = safe;
        int number = 2;
        while (!used.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = safe.substring(0, extension) + " (" + number++ + ")" + safe.substring(extension);
        }
        return candidate;
    }
}
