package com.icbc.val.web.controller.lineage;

import com.icbc.val.api.lineage.dto.LineageCatalogDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPublicationDTO;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.common.PlainResult;
import com.icbc.val.api.lineage.param.LineageCatalogPublicationParam;
import com.icbc.val.web.audit.annotation.OperationAudit;
import com.icbc.val.domain.model.audit.AuditEventType;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Maintenance API for operators; no page or direct SQL editing is required. */
@RestController
@RequestMapping("/lineage-service/catalogs")
public class LineageCatalogController {
    private static final String SUCCESS_MESSAGE = "success";

    private final LineageService store;

    public LineageCatalogController(LineageService store) {
        this.store = store;
    }

    @GetMapping("/metadata")
    public PlainResult<com.icbc.val.api.lineage.dto.LineageMetadataDTO> metadata() {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.metadata());
    }

    @GetMapping("/applications")
    public PlainResult<java.util.List<String>> applications() {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.applications());
    }

    @PostMapping("/metadata/preview")
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_DQC_PREVIEW", functionName = "预览 DQC 元数据刷新",
            eventType = AuditEventType.QUERY, targetType = "LINEAGE", targetId = "lineage-catalog", targetName = "血缘数据")
    public PlainResult<com.icbc.val.api.lineage.dto.LineageMetadataPreviewDTO> previewMetadata() {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.previewMetadata());
    }

    @PostMapping("/metadata/publish")
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_DQC_PUBLISH", functionName = "发布 DQC 元数据刷新",
            eventType = AuditEventType.PUBLISH, targetType = "LINEAGE", targetId = "#result.result.version", targetName = "血缘数据")
    public PlainResult<LineageCatalogPublicationDTO> publishMetadata(
            @Valid @RequestBody com.icbc.val.api.lineage.param.LineageMetadataPublicationParam request) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.publishMetadata(request.previewToken()));
    }

    @GetMapping
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_CATALOG_QUERY", functionName = "查看血缘配置",
            eventType = AuditEventType.QUERY, targetType = "LINEAGE", targetId = "lineage-catalog", targetName = "血缘配置")
    public PlainResult<LineageCatalogDTO> current() {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.catalogs());
    }

    @PostMapping("/preview")
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_CATALOG_PREVIEW", functionName = "预览血缘配置变更",
            eventType = AuditEventType.QUERY, targetType = "LINEAGE", targetId = "lineage-catalog", targetName = "血缘数据")
    public PlainResult<LineageCatalogPreviewDTO> preview(@RequestBody Map<String, Object> patch) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.previewCatalog(patch));
    }

    @PostMapping("/publish")
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_CATALOG_PUBLISH", functionName = "发布血缘配置",
            eventType = AuditEventType.PUBLISH, targetType = "LINEAGE", targetId = "#result.result.version", targetName = "血缘数据")
    public PlainResult<LineageCatalogPublicationDTO> publish(@Valid @RequestBody LineageCatalogPublicationParam request) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.publishCatalog(request.patch(), request.previewToken()));
    }

}
