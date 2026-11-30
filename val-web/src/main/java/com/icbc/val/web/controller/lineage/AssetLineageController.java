package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.AssetLineageQueryService;
import com.icbc.val.api.lineage.dto.AssetLineageResolutionDTO;
import com.icbc.val.api.lineage.dto.AssetLineageResultDTO;
import com.icbc.val.api.lineage.dto.AssetLineageSummaryDTO;
import com.icbc.val.api.lineage.dto.AssetUpstreamTablesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessGraphDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagsDTO;
import com.icbc.val.api.lineage.dto.LineageGraphDTO;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;
import com.icbc.val.common.PlainResult;
import com.icbc.val.domain.model.audit.AuditEventType;
import com.icbc.val.web.audit.annotation.OperationAudit;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 内网资产页面使用的血缘入口，以英文表名及可选应用/schema 定位资产，支持同名表候选确认。 */
@RestController
@RequestMapping("/lineage-service/asset-lineage")
public class AssetLineageController {
    private static final String SUCCESS_MESSAGE = "success";

    private final AssetLineageQueryService queries;

    public AssetLineageController(AssetLineageQueryService queries) {
        this.queries = queries;
    }

    @PostMapping("/resolve")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSET_RESOLVE",
            functionName = "查询血缘资产候选",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE",
            targetId = "#param.nodeId",
            targetName = "#param.tableEnName")
    public PlainResult<AssetLineageResolutionDTO> resolve(
            @Valid @RequestBody AssetLineagePageParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.resolve(param));
    }

    @PostMapping("/summary")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSET_SUMMARY",
            functionName = "查询血缘摘要",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE",
            targetId = "#param.nodeId",
            targetName = "#param.tableEnName")
    public PlainResult<AssetLineageResultDTO<AssetLineageSummaryDTO>> summary(
            @Valid @RequestBody AssetLineagePageParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.summary(param));
    }

    @GetMapping("/upstream-tables")
    @OperationAudit(menuName = "血缘管理", functionCode = "LINEAGE_ASSET_UPSTREAM_TABLES",
            functionName = "查询同名表的全部上游表名", eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE", targetName = "#table")
    public PlainResult<AssetUpstreamTablesDTO> upstreamTables(
            @RequestParam("belongApp") String application,
            @RequestParam("tableEnName") String table,
            @RequestParam(name = "maxTables", defaultValue = "20000") int maxTables) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.upstreamTables(application, table, maxTables));
    }

    @GetMapping("/graph")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSET_GRAPH",
            functionName = "查看资产血缘详情",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE",
            targetId = "#nodeId",
            targetName = "#table")
    public PlainResult<AssetLineageResultDTO<LineageGraphDTO>> graph(
            @RequestParam("tableEnName") String table,
            @RequestParam(name = "belongApp", defaultValue = "") String application,
            @RequestParam(name = "dbSchema", defaultValue = "") String schema,
            @RequestParam(name = "nodeId", defaultValue = "") String nodeId,
            @RequestParam(defaultValue = "mapped") String view,
            @RequestParam(name = "fieldName", defaultValue = "") String field,
            @RequestParam(defaultValue = "both") String direction,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "120") int maxNodes,
            @RequestParam(name = "includeConstants", defaultValue = "false") boolean constants,
            @RequestParam(name = "maxEdges", defaultValue = "1000") int maxEdges) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                queries.graph(
                        new AssetLineageTableParam(table, application, schema, nodeId, view),
                        field,
                        direction,
                        new LineageTraversalDO(depth, maxNodes, constants, maxEdges)));
    }

    @PostMapping("/business-tags")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSET_TAGS",
            functionName = "查询资产血缘业务标签",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE",
            targetId = "#param.nodeId",
            targetName = "#param.tableEnName")
    public PlainResult<AssetLineageResultDTO<LineageBusinessTagsDTO>> businessTags(
            @Valid @RequestBody AssetLineageTagQueryParam param) {
        return PlainResult.buildSuccessResult(SUCCESS_MESSAGE, queries.businessTags(param));
    }

    @GetMapping("/business-lineage")
    @OperationAudit(
            menuName = "血缘管理",
            functionCode = "LINEAGE_ASSET_BUSINESS",
            functionName = "查看资产业务血缘",
            eventType = AuditEventType.QUERY,
            targetType = "LINEAGE_TABLE",
            targetId = "#nodeId",
            targetName = "#table")
    public PlainResult<AssetLineageResultDTO<LineageBusinessGraphDTO>> businessLineage(
            @RequestParam("tableEnName") String table,
            @RequestParam(name = "belongApp", defaultValue = "") String application,
            @RequestParam(name = "dbSchema", defaultValue = "") String schema,
            @RequestParam(name = "nodeId", defaultValue = "") String nodeId,
            @RequestParam(defaultValue = "mapped") String view,
            @RequestParam("fieldName") String field,
            @RequestParam String tag,
            @RequestParam(defaultValue = "upstream") String direction,
            @RequestParam(defaultValue = "1") int depth,
            @RequestParam(name = "maxNodes", defaultValue = "120") int maxNodes,
            @RequestParam(name = "includeConstants", defaultValue = "false") boolean constants,
            @RequestParam(name = "maxEdges", defaultValue = "1000") int maxEdges,
            @RequestParam(name = "scopeMode", defaultValue = "proven") String scopeMode) {
        return PlainResult.buildSuccessResult(
                SUCCESS_MESSAGE,
                queries.businessLineage(
                        new AssetLineageTableParam(table, application, schema, nodeId, view),
                        field,
                        tag,
                        direction,
                        new LineageTraversalDO(depth, maxNodes, constants, maxEdges),
                        scopeMode));
    }
}
