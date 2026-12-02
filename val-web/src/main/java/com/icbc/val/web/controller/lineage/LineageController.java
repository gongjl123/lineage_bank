package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.dto.LineageAssociatedTablesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessBranchesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessGraphDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagsDTO;
import com.icbc.val.api.lineage.dto.LineageDefinitionsPageDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentDetailDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentsDTO;
import com.icbc.val.api.lineage.dto.LineageEvidencePageDTO;
import com.icbc.val.api.lineage.dto.LineageGraphDTO;
import com.icbc.val.api.lineage.dto.LineageImpactDTO;
import com.icbc.val.api.lineage.dto.LineageImportJobDTO;
import com.icbc.val.api.lineage.dto.LineageIssueDTO;
import com.icbc.val.api.lineage.dto.LineageJobStatusDTO;
import com.icbc.val.api.lineage.dto.LineageJobSubmissionDTO;
import com.icbc.val.api.lineage.dto.LineageLinesDTO;
import com.icbc.val.api.lineage.dto.LineageMappingStatusDTO;
import com.icbc.val.api.lineage.dto.LineageNodeDTO;
import com.icbc.val.common.PlainPage;
import com.icbc.val.api.lineage.dto.LineageReassignmentPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageStatsDTO;
import com.icbc.val.api.lineage.dto.LineageTableMappingsDTO;
import com.icbc.val.api.lineage.dto.LineageTablePathDTO;
import com.icbc.val.api.lineage.dto.LineageUploadCancellationDTO;
import com.icbc.val.api.lineage.dto.LineageUploadLimitsDTO;
import com.icbc.val.api.lineage.dto.LineageUploadReceiptDTO;
import com.icbc.val.api.lineage.dto.LineageUploadSessionDTO;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;

import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.LineageQueryService;
import com.icbc.val.common.PlainResult;
import com.icbc.val.api.lineage.LineageUploadService;
import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.api.lineage.param.LineageDeleteDocumentsParam;
import com.icbc.val.api.lineage.param.LineageReassignmentParam;
import com.icbc.val.api.lineage.param.LineageReassignmentSubmission;
import com.icbc.val.api.lineage.param.LineageUploadManifestParam;
import com.icbc.val.api.lineage.param.LineageUploadPart;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.web.audit.annotation.OperationAudit;
import com.icbc.val.domain.model.audit.AuditEventType;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 血缘查询、文档管理和导入任务的 HTTP 入口；统一返回内网 PlainResult，业务处理委托给应用服务。 */
@RestController
@RequestMapping("/lineage-service")
public class LineageController {
    private static final String SUCCESS_MESSAGE = "success";
    private static final int MAX_UPLOAD_GROUP_FILES = 150;
    private static final long MAX_UPLOAD_GROUP_BYTES = 16L * 1024 * 1024;


    private final LineageService store;
    private final LineageQueryService queries;
    private final LineageImportJobService jobs;
    private final LineageUploadService uploads;

    public LineageController(
            LineageService store,
            LineageImportJobService jobs,
            LineageUploadService uploads,
            LineageQueryService queries) {
        this.store = store;
        this.queries = queries;
        this.jobs = jobs;
        this.uploads = uploads;
    }

    @GetMapping("/lines")
    public PlainResult<LineageLinesDTO> lines(@RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.lines(view));
    }

    @GetMapping("/stats")
    public PlainResult<LineageStatsDTO> stats(@RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.stats(view));
    }

    @PostMapping("/table-mappings")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_MAPPING_QUERY",
            functionName = "查询血缘表映射",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-mappings",
            targetName = "血缘表映射")
    public PlainResult<LineageTableMappingsDTO> tableMappings(
            @Valid @RequestBody LineageMappingQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.tableMappings(param));
    }

    @PostMapping("/mapping-status")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_MAPPING_STATUS",
            functionName = "查询血缘映射状态",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-mappings",
            targetName = "血缘映射状态")
    public PlainResult<LineageMappingStatusDTO> mappingStatus(
            @Valid @RequestBody LineageMappingQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.mappingStatus(param));
    }

    @PostMapping("/business-tags")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_TAG_QUERY",
            functionName = "查询血缘业务标签",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#param.id",
            targetName = "血缘业务标签")
    public PlainResult<LineageBusinessTagsDTO> businessTags(
            @Valid @RequestBody LineageTagQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.businessTags(param));
    }

    @GetMapping("/business-upstream")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_BUSINESS_UPSTREAM",
            functionName = "查询业务上游血缘",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "业务上游血缘")
    public PlainResult<LineageBusinessGraphDTO> businessUpstream(
            @RequestParam String id,
            @RequestParam String tag,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "120") int maxNodes,
            @RequestParam(name = "includeConstants", defaultValue = "false")
                    boolean includeConstants,
            @RequestParam(name = "maxEdges", defaultValue = "1000") int maxEdges,
            @RequestParam(defaultValue = "mapped") String view,
            @RequestParam(name = "scopeMode", defaultValue = "proven") String scopeMode) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                queries.businessUpstream(
                        id,
                        tag,
                        new LineageTraversalDO(depth, maxNodes, includeConstants, maxEdges),
                        view,
                        scopeMode));
    }

    @GetMapping("/business-lineage")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_BUSINESS_QUERY",
            functionName = "查询业务血缘",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "业务血缘")
    public PlainResult<LineageBusinessGraphDTO> businessLineage(
            @RequestParam String id,
            @RequestParam String tag,
            @RequestParam(defaultValue = "both") String direction,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "120") int maxNodes,
            @RequestParam(name = "includeConstants", defaultValue = "false")
                    boolean includeConstants,
            @RequestParam(name = "maxEdges", defaultValue = "1000") int maxEdges,
            @RequestParam(defaultValue = "mapped") String view,
            @RequestParam(name = "scopeMode", defaultValue = "proven") String scopeMode) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                queries.businessLineage(
                        id,
                        tag,
                        direction,
                        new LineageTraversalDO(depth, maxNodes, includeConstants, maxEdges),
                        view,
                        scopeMode));
    }

    @PostMapping("/business-branches")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_BRANCH_QUERY",
            functionName = "查询血缘业务分支",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#param.id",
            targetName = "血缘业务分支")
    public PlainResult<LineageBusinessBranchesDTO> businessBranches(
            @Valid @RequestBody LineageBranchQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.businessBranches(param));
    }

    @PostMapping("/business-label-evidence")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_BUSINESS_EVIDENCE",
            functionName = "查询血缘业务标签依据",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#param.id",
            targetName = "血缘业务标签依据")
    public PlainResult<LineageBusinessEvidenceDTO> businessEvidence(
            @Valid @RequestBody LineageBusinessEvidenceQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.businessEvidence(param));
    }

    @PostMapping("/nodes")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_NODE_SEARCH",
            functionName = "查询血缘节点列表",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-nodes",
            targetName = "血缘节点列表")
    public PlainResult<PlainPage<LineageNodeDTO>> nodes(
            @Valid @RequestBody LineageNodeQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.nodes(param));
    }

    @GetMapping("/node")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_NODE_DETAIL",
            functionName = "查看血缘节点",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "血缘节点")
    public PlainResult<LineageNodeDTO> node(
            @RequestParam String id, @RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.node(id, view));
    }

    @GetMapping({"/graph", "/trace"})
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_GRAPH_QUERY",
            functionName = "查看血缘详情",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "血缘图")
    public PlainResult<LineageGraphDTO> graph(
            @RequestParam String id,
            @RequestParam(defaultValue = "both") String direction,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "120") int maxNodes,
            @RequestParam(name = "includeConstants", defaultValue = "false")
                    boolean includeConstants,
            @RequestParam(name = "maxEdges", defaultValue = "1000") int maxEdges,
            @RequestParam(name = "businessTag", defaultValue = "") String businessTag,
            @RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                queries.graph(
                        id,
                        direction,
                        new LineageTraversalDO(depth, maxNodes, includeConstants, maxEdges),
                        businessTag,
                        view));
    }

    @GetMapping("/impact")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_IMPACT_QUERY",
            functionName = "查询血缘影响范围",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "血缘影响范围")
    public PlainResult<LineageImpactDTO> impact(
            @RequestParam String id,
            @RequestParam(defaultValue = "100") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "20000") int maxNodes,
            @RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.impact(id, depth, maxNodes, view));
    }

    @GetMapping("/associated-tables")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSOCIATED_TABLES",
            functionName = "查询血缘关联表",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "血缘关联表")
    public PlainResult<LineageAssociatedTablesDTO> associatedTables(
            @RequestParam String id,
            @RequestParam(name = "maxNodes", defaultValue = "20000") int maxNodes,
            @RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE, queries.associatedTables(id, maxNodes, view));
    }

    @GetMapping("/table-path")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_TABLE_PATH",
            functionName = "查询表间血缘路径",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#id",
            targetName = "表间血缘路径")
    public PlainResult<LineageTablePathDTO> tablePath(
            @RequestParam String id,
            @RequestParam String target,
            @RequestParam String direction,
            @RequestParam(name = "maxNodes", defaultValue = "20000") int maxNodes,
            @RequestParam(name = "businessTag", defaultValue = "") String businessTag,
            @RequestParam(defaultValue = "mapped") String view) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE, queries.tablePath(id, target, direction, maxNodes, businessTag, view));
    }

    @PostMapping("/evidence")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_EVIDENCE_QUERY",
            functionName = "查看血缘加工依据",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#param.id",
            targetName = "血缘加工依据")
    public PlainResult<LineageEvidencePageDTO> evidence(
            @Valid @RequestBody LineageEvidenceQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.evidence(param));
    }

    @PostMapping("/definitions")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_DEFINITION_QUERY",
            functionName = "查看血缘加工定义",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_NODE",
            targetId = "#param.id",
            targetName = "血缘加工定义")
    public PlainResult<LineageDefinitionsPageDTO> definitions(
            @Valid @RequestBody LineageDefinitionQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.definitions(param));
    }

    @PostMapping("/issues")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ISSUE_QUERY",
            functionName = "查询血缘诊断信息",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-issues",
            targetName = "血缘诊断信息")
    public PlainResult<PlainPage<LineageIssueDTO>> issues(
            @Valid @RequestBody LineageIssueQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.issues(param));
    }

    @GetMapping("/document")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_DOCUMENT_DETAIL",
            functionName = "查看血缘文档",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_DOCUMENT",
            targetId = "#id",
            targetName = "血缘文档")
    public PlainResult<LineageDocumentDetailDTO> document(
            @RequestParam String id, @RequestParam(defaultValue = "false") boolean original) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.document(id, original));
    }

    @PostMapping("/document-files")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_DOCUMENT_QUERY",
            functionName = "查询血缘文档列表",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "lineage-documents",
            targetName = "血缘文档列表")
    public PlainResult<LineageDocumentsDTO> documentFiles(
            @Valid @RequestBody LineageDocumentQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, store.documents(param));
    }

    @PostMapping("/document-files/reassign/preview")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_REASSIGN_PREVIEW",
            functionName = "预览条线调整",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE",
            targetId = "#request.documents",
            targetName = "血缘数据")
    public PlainResult<LineageReassignmentPreviewDTO> previewReassignment(
            @Valid @RequestBody LineageReassignmentParam request) {
        var scope =
                store.resolveImportScope(
                        request.application(), request.schema(), request.catalogVersion());
        if (scope == null && (request.targetLine() == null || request.targetLine().isBlank())) {
            throw new IllegalArgumentException("请选择更正范围");
        }
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                scope == null
                        ? store.previewReassignment(
                                request.documents(), BusinessLine.from(request.targetLine()))
                        : store.previewScopedReassignment(request.documents(), scope));
    }

    @PostMapping("/document-files/reassign")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_REASSIGN",
            functionName = "提交条线调整任务",
            eventType = AuditEventType.UPDATE,
            targetType = "LINEAGE",
            targetId = "#result.result.id",
            targetName = "血缘数据")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PlainResult<LineageImportJobDTO> reassign(
            @Validated(LineageReassignmentSubmission.class) @RequestBody
                    LineageReassignmentParam request) {
        var scope =
                store.resolveImportScope(
                        request.application(), request.schema(), request.catalogVersion());
        if (scope == null && (request.targetLine() == null || request.targetLine().isBlank())) {
            throw new IllegalArgumentException("请选择更正范围");
        }
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                new LineageImportJobDTO(
                        scope == null
                                ? jobs.submitReassignment(
                                        request.documents(),
                                        BusinessLine.from(request.targetLine()),
                                        request.previewToken())
                                : jobs.submitScopedReassignment(
                                        request.documents(), scope, request.previewToken())));
    }

    @DeleteMapping("/documents")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_DOCUMENT_DELETE",
            functionName = "删除血缘文档",
            eventType = AuditEventType.DELETE,
            targetType = "LINEAGE",
            targetId = "#request.ids",
            targetName = "血缘数据")
    public PlainResult<LineageWriteResultDTO> deleteDocuments(
            @Valid @RequestBody LineageDeleteDocumentsParam request) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE, store.deleteDocuments(new LineageDocumentIds(request.ids())));
    }

    // 后台进度轮询不记操作审计，创建、提交、取消操作仍保留审计。
    @GetMapping("/import-jobs/{id}")
    public PlainResult<LineageJobStatusDTO> importJobStatus(@PathVariable String id) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, jobs.get(id));
    }

    @GetMapping("/import-limits")
    public PlainResult<LineageUploadLimitsDTO> importLimits() {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, uploads.limits());
    }

    @PostMapping("/import-sessions")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_UPLOAD_CREATE",
            functionName = "创建文件上传会话",
            eventType = AuditEventType.CREATE,
            targetType = "LINEAGE",
            targetId = "#result.result.id",
            targetName = "血缘数据")
    @ResponseStatus(HttpStatus.CREATED)
    public PlainResult<LineageUploadSessionDTO> createUpload(
            @Valid @RequestBody LineageUploadManifestParam manifest,
            @RequestParam(defaultValue = "east") String line) {
        var scope =
                store.resolveImportScope(
                        manifest.application(), manifest.schema(), manifest.catalogVersion());
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                scope == null
                        ? uploads.create(manifest.documents(), BusinessLine.from(line))
                        : uploads.createScoped(manifest.documents(), scope));
    }

    // 上传进度轮询和恢复会话读取不记操作审计。
    @GetMapping("/import-sessions/{id}")
    public PlainResult<LineageUploadSessionDTO> uploadStatus(@PathVariable String id) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, uploads.get(id));
    }

    @PutMapping("/import-sessions/{id}/files/{index}")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_UPLOAD_FILE",
            functionName = "上传血缘文件",
            eventType = AuditEventType.UPDATE,
            targetType = "LINEAGE",
            targetId = "#id",
            targetName = "血缘数据")
    public PlainResult<LineageUploadReceiptDTO> uploadFile(
            @PathVariable String id, @PathVariable int index, HttpServletRequest request)
            throws IOException {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                uploads.upload(
                        id, index, request.getInputStream(), request.getContentLengthLong()));
    }

    @PostMapping(value = "/import-sessions/{id}/files/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_UPLOAD_FILE_GROUP",
            functionName = "分组上传血缘文件",
            eventType = AuditEventType.UPDATE,
            targetType = "LINEAGE",
            targetId = "#id",
            targetName = "血缘数据")
    public PlainResult<Integer> uploadFileGroup(
            @PathVariable String id, @RequestParam MultiValueMap<String, MultipartFile> files)
            throws IOException {
        validateUploadGroup(files);
        List<LineageUploadPart> parts = new ArrayList<>();
        for (var entry : files.entrySet()) {
            MultipartFile file = entry.getValue().get(0);
            parts.add(new LineageUploadPart(Integer.parseInt(entry.getKey()), file::getInputStream, file.getSize()));
        }
        uploads.uploadBatch(id, parts);
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, files.size());
    }

    private static void validateUploadGroup(MultiValueMap<String, MultipartFile> files) {
        if (files.isEmpty() || files.size() > MAX_UPLOAD_GROUP_FILES) {
            throw new LineageUploadException("每组须上传 1 至 " + MAX_UPLOAD_GROUP_FILES + " 份文件。");
        }
        long bytes = 0;
        for (var entry : files.entrySet()) {
            if (entry.getValue().size() != 1 || !entry.getKey().matches("0|[1-9][0-9]{0,8}")) {
                throw new LineageUploadException("上传组包含无效或重复的文件序号。");
            }
            bytes += entry.getValue().get(0).getSize();
            if (bytes > MAX_UPLOAD_GROUP_BYTES) {
                throw new LineageUploadException(
                        "每组上传的文件总大小不能超过 16 MiB。",
                        LineageUploadException.Status.PAYLOAD_TOO_LARGE);
            }
        }
    }

    @PostMapping("/import-sessions/{id}/submit")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_UPLOAD_SUBMIT",
            functionName = "提交文件导入任务",
            eventType = AuditEventType.IMPORT,
            targetType = "LINEAGE",
            targetId = "#id",
            targetName = "血缘数据")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PlainResult<LineageJobSubmissionDTO> submitUpload(
            @PathVariable String id,
            @RequestParam(name = "dryRun", defaultValue = "false") boolean dryRun,
            @Valid @RequestBody(required = false)
                    com.icbc.val.api.lineage.param.LineageImportDecisionsParam request) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                uploads.submit(
                        id,
                        dryRun,
                        jobs,
                        request == null || request.decisions() == null
                                ? List.of()
                                : request.decisions()));
    }

    @DeleteMapping("/import-sessions/{id}")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_UPLOAD_CANCEL",
            functionName = "取消文件上传会话",
            eventType = AuditEventType.DELETE,
            targetType = "LINEAGE",
            targetId = "#id",
            targetName = "血缘数据")
    public PlainResult<LineageUploadCancellationDTO> cancelUpload(@PathVariable String id) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, uploads.cancel(id));
    }
}
