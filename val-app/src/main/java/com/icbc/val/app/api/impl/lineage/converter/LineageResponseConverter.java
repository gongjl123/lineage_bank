package com.icbc.val.app.api.impl.lineage.converter;

import com.icbc.val.api.lineage.dto.LineageAssociatedTablesDTO;
import com.icbc.val.api.lineage.dto.LineageAssociatedTablesSummaryDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessBranchDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessBranchesDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessFilterDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessGraphDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessLabelDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessLabelEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessLabelSourceDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessProofDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagDTO;
import com.icbc.val.api.lineage.dto.LineageBusinessTagsDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogChangeDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDiffDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDiffMappingsDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDiffNamesDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPublicationDTO;
import com.icbc.val.api.lineage.dto.LineageClusterStatusDTO;
import com.icbc.val.api.lineage.dto.LineageDefinitionDTO;
import com.icbc.val.api.lineage.dto.LineageDefinitionsPageDTO;
import com.icbc.val.api.lineage.dto.LineageDirectionSummaryDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentDetailDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentsDTO;
import com.icbc.val.api.lineage.dto.LineageEdgeDTO;
import com.icbc.val.api.lineage.dto.LineageEvidenceDTO;
import com.icbc.val.api.lineage.dto.LineageEvidencePageDTO;
import com.icbc.val.api.lineage.dto.LineageGraphDTO;
import com.icbc.val.api.lineage.dto.LineageImpactDTO;
import com.icbc.val.api.lineage.dto.LineageIssueDTO;
import com.icbc.val.api.lineage.dto.LineageJobStatusDTO;
import com.icbc.val.api.lineage.dto.LineageJobSubmissionDTO;
import com.icbc.val.api.lineage.dto.LineageLineDTO;
import com.icbc.val.api.lineage.dto.LineageLinesDTO;
import com.icbc.val.api.lineage.dto.LineageMappingBasisDTO;
import com.icbc.val.api.lineage.dto.LineageMappingBasisRowDTO;
import com.icbc.val.api.lineage.dto.LineageMappingConnectivityDTO;
import com.icbc.val.api.lineage.dto.LineageMappingMemberDTO;
import com.icbc.val.api.lineage.dto.LineageMappingStatusDTO;
import com.icbc.val.api.lineage.dto.LineageMappingStatusItemDTO;
import com.icbc.val.api.lineage.dto.LineageMappingSummaryDTO;
import com.icbc.val.api.lineage.dto.LineageNameDictionarySummaryDTO;
import com.icbc.val.api.lineage.dto.LineageNodeDTO;
import com.icbc.val.api.lineage.dto.LineageNullableFieldDTO;
import com.icbc.val.api.lineage.dto.LineageOriginalCountsDTO;
import com.icbc.val.common.PlainPage;
import com.icbc.val.api.lineage.dto.LineageReassignmentItemDTO;
import com.icbc.val.api.lineage.dto.LineageReassignmentPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageRevisionDTO;
import com.icbc.val.api.lineage.dto.LineageSourceDTO;
import com.icbc.val.api.lineage.dto.LineageSqlAnalysisDTO;
import com.icbc.val.api.lineage.dto.LineageSqlStatisticsDTO;
import com.icbc.val.api.lineage.dto.LineageStatsDTO;
import com.icbc.val.api.lineage.dto.LineageTableMappingDTO;
import com.icbc.val.api.lineage.dto.LineageTableMappingsDTO;
import com.icbc.val.api.lineage.dto.LineageTablePathDTO;
import com.icbc.val.api.lineage.dto.LineageUploadCancellationDTO;
import com.icbc.val.api.lineage.dto.LineageUploadFileDTO;
import com.icbc.val.api.lineage.dto.LineageUploadLimitsDTO;
import com.icbc.val.api.lineage.dto.LineageUploadReceiptDTO;
import com.icbc.val.api.lineage.dto.LineageUploadSessionDTO;
import com.icbc.val.api.lineage.dto.LineageValueCorrectionDTO;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Function;

/** 在应用服务边界显式转换返回对象；固定响应字段直接赋值，避免 JSON 序列化再反序列化。
 * 紧凑图记录与持久化任务载荷保留在内部，只把本次请求需要的结果转换为 DTO。
 */
public final class LineageResponseConverter {
    private static final String ADDED_KEY = "added";
    private static final String APPLICATION_KEY = "application";
    private static final String APPROXIMATION_KEY = "approximation";
    private static final String BOUNDARY_KEY = "boundary";
    private static final String BUSINESS_LINE_KEY = "business_line";
    private static final String BUSINESS_PROPAGATED_KEY = "business_propagated";
    private static final String BUSINESS_SCOPE_KEY = "business_scope";
    private static final String BUSINESS_SUMMARY_KEY = "business_summary";
    private static final String BUSINESS_TAG_KEY = "business_tag";
    private static final String CHANGED_KEY = "changed";
    private static final String COLUMNS_KEY = "columns";
    private static final String CONFIGURATION_FINGERPRINT_KEY = "configuration_fingerprint";
    private static final String DATASET_ID_KEY = "dataset_id";
    private static final String DEPTH_KEY = "depth";
    private static final String DERIVATIONS_KEY = "derivations";
    private static final String DERIVATION_INDEX_KEY = "derivation_index";
    private static final String DIRECTION_KEY = "direction";
    private static final String DOCUMENT_KEY = "document";
    private static final String EDGES_KEY = "edges";
    private static final String FIELD_COUNT_KEY = "field_count";
    private static final String FILENAME_KEY = "filename";
    private static final String FINGERPRINT_KEY = "fingerprint";
    private static final String INDEX_KEY = "index";
    private static final String ISSUES_KEY = "issues";
    private static final String ITEMS_KEY = "items";
    private static final String LEVEL_KEY = "level";
    private static final String LINEAGE_VIEW_KEY = "lineage_view";
    private static final String MAPPING_RULE_KEY = "mapping_rule";
    private static final String MESSAGE_KEY = "message";
    private static final String NODES_KEY = "nodes";
    private static final String OFFSET_KEY = "offset";
    private static final String ORIGINAL_TARGET_KEY = "original_target";
    private static final String REASONS_KEY = "reasons";
    private static final String REASON_KEY = "reason";
    private static final String RELATIONS_KEY = "relations";
    private static final String REVISION_KEY = "revision";
    private static final String SCHEMA_KEY = "schema";
    private static final String SCOPE_KEY = "scope";
    private static final String SCRIPT_NAME_KEY = "script_name";
    private static final String SHEETS_KEY = "sheets";
    private static final String SOURCE_KEY = "source";
    private static final String STATUS_KEY = "status";
    private static final String STORAGE_SOURCE_KEY = "storage_source";
    private static final String SUMMARY_KEY = "summary";
    private static final String TABLES_KEY = "tables";
    private static final String TARGET_KEY = "target";
    private static final String TOTAL_EDGES_KEY = "total_edges";
    private static final String TOTAL_KEY = "total";
    private static final String TRUNCATED_KEY = "truncated";
    private static final String UPDATED_KEY = "updated";
    private static final String UPLOADED_KEY = "uploaded";
    private static final String VERSION_KEY = "version";

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private LineageResponseConverter() {}

    public static LineageUploadSessionDTO uploadSession(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageUploadSessionDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageUploadSessionDTO(
                text(row.get(APPLICATION_KEY)),
                text(row.get(SCHEMA_KEY)),
                number(row.get("catalog_version")),
                list(row.get("files"), LineageResponseConverter::uploadFile),
                text(row.get("id")),
                number(row.get("ignored")),
                number(row.get("inflight")),
                text(row.get("job_id")),
                text(row.get("line")),
                number(row.get("received")),
                text(row.get(STATUS_KEY)),
                number(row.get(TOTAL_KEY)),
                number(row.get("total_bytes")),
                number(row.get(UPLOADED_KEY)),
                number(row.get("uploaded_bytes")));
    }

    public static LineageUploadReceiptDTO uploadReceipt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageUploadReceiptDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageUploadReceiptDTO(
                number(row.get(INDEX_KEY)), text(row.get("sha256")), bool(row.get(UPLOADED_KEY)));
    }

    public static LineageJobSubmissionDTO jobSubmission(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageJobSubmissionDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageJobSubmissionDTO(bool(row.get("existing")), text(row.get("id")));
    }

    public static LineageUploadCancellationDTO uploadCancellation(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageUploadCancellationDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageUploadCancellationDTO(text(row.get("id")), text(row.get(STATUS_KEY)));
    }

    public static LineageLinesDTO lines(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageLinesDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageLinesDTO(
                list(row.get(ITEMS_KEY), LineageResponseConverter::line),
                text(row.get(LINEAGE_VIEW_KEY)));
    }

    public static LineageStatsDTO stats(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageStatsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageStatsDTO(
                number(row.get("column_edges")),
                number(row.get(COLUMNS_KEY)),
                number(row.get("constants")),
                counts(row.get("cycles")),
                number(row.get(DERIVATIONS_KEY)),
                number(row.get("documents")),
                number(row.get("entities")),
                number(row.get("external_columns")),
                number(row.get("external_tables")),
                counts(row.get("issue_counts")),
                number(row.get(ISSUES_KEY)),
                text(row.get(LINEAGE_VIEW_KEY)),
                mappingConnectivity(row.get("mapping_connectivity")),
                strings(row.get("namespaces")),
                originalCounts(row.get("original_counts")),
                number(row.get(RELATIONS_KEY)),
                sqlStatistics(row.get("sql_analysis")),
                number(row.get("table_edges")),
                number(row.get(TABLES_KEY)));
    }

    public static LineageTableMappingsDTO tableMappings(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageTableMappingsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageTableMappingsDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::tableMapping)),
                mappingSummary(row.get(SUMMARY_KEY)));
    }

    public static LineageMappingStatusDTO mappingStatus(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingStatusDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingStatusDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::mappingStatusItem)),
                mappingConnectivity(row.get(SUMMARY_KEY)));
    }

    public static PlainPage<LineageNodeDTO> nodes(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        Map<String, ?> row = object(value);
        return LineagePages.of(
                number(row.get(TOTAL_KEY)),
                number(row.get(OFFSET_KEY)),
                pageSize,
                list(row.get(ITEMS_KEY), LineageResponseConverter::node));
    }

    public static LineageNodeDTO node(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageNodeDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageNodeDTO(
                text(row.get(APPLICATION_KEY)),
                text(row.get(SCHEMA_KEY)),
                text(row.get("table_name_status")),
                text(row.get("metadata_source")),
                bool(row.get("name_missing")),
                number(row.get("business_branch_count")),
                number(row.get("business_evidence_count")),
                number(row.get("business_field_count")),
                bool(row.get("business_match")),
                text(row.get("chinese_name")),
                bool(row.get("cyclic")),
                bool(row.get("defined")),
                strings(row.get("defined_lines")),
                text(row.get("display_qualified_name")),
                text(row.get("display_table")),
                number(row.get("distance")),
                number(row.get("downstream_count")),
                row.containsKey("downstream_distance")
                        ? new LineageNullableFieldDTO<>(number(row.get("downstream_distance")))
                        : null,
                number(row.get(FIELD_COUNT_KEY)),
                text(row.get("id")),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get("mapping_candidate")),
                bool(row.get("mapping_changed")),
                bool(row.get("mapping_configured")),
                bool(row.get("mapping_grouped")),
                number(row.get("mapping_member_count")),
                list(row.get("mapping_members"), LineageResponseConverter::mappingMember),
                text(row.get("mapping_message")),
                bool(row.get("mapping_pending")),
                strings(row.get("mapping_sheets")),
                text(row.get("mapping_status")),
                bool(row.get("multi_node_cycle")),
                text(row.get("name")),
                strings(row.get("name_candidates")),
                jsonlist(row.get("name_dictionary_basis")),
                text(row.get("name_status")),
                text(row.get("namespace")),
                strings(row.get("original_ids")),
                strings(row.get("original_names")),
                text(row.get("original_qualified_name")),
                text(row.get("original_table")),
                row.containsKey("parent_id")
                        ? new LineageNullableFieldDTO<>(text(row.get("parent_id")))
                        : null,
                number(row.get("pending_field_count")),
                row.containsKey("predecessor")
                        ? new LineageNullableFieldDTO<>(text(row.get("predecessor")))
                        : null,
                text(row.get("qualified_name")),
                strings(row.get("referenced_lines")),
                number(row.get("self_reference_count")),
                bool(row.get("source_review_required")),
                text(row.get("table_chinese_name")),
                text(row.get("type")),
                bool(row.get("unresolved")),
                number(row.get("upstream_count")),
                row.containsKey("upstream_distance")
                        ? new LineageNullableFieldDTO<>(number(row.get("upstream_distance")))
                        : null);
    }

    public static LineageGraphDTO graph(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageGraphDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageGraphDTO(
                bool(row.get(APPROXIMATION_KEY)),
                strings(row.get(BOUNDARY_KEY)),
                bool(row.get(BUSINESS_PROPAGATED_KEY)),
                text(row.get(BUSINESS_SCOPE_KEY)),
                businessTag(row.get(BUSINESS_SUMMARY_KEY)),
                text(row.get(BUSINESS_TAG_KEY)),
                number(row.get(DEPTH_KEY)),
                text(row.get(DIRECTION_KEY)),
                text(row.get("edge_scope")),
                list(row.get(EDGES_KEY), LineageResponseConverter::edge),
                text(row.get(LEVEL_KEY)),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get(MAPPING_RULE_KEY)),
                list(row.get(NODES_KEY), LineageResponseConverter::node),
                strings(row.get(REASONS_KEY)),
                text(row.get("root")),
                text(row.get(SCOPE_KEY)),
                bool(row.get("table_self_edges_hidden")),
                number(row.get(TOTAL_EDGES_KEY)),
                bool(row.get(TRUNCATED_KEY)),
                bool(row.get("value_lineage")));
    }

    public static LineageImpactDTO impact(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageImpactDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageImpactDTO(
                strings(row.get("affected_tables")),
                bool(row.get(APPROXIMATION_KEY)),
                strings(row.get(BOUNDARY_KEY)),
                number(row.get("direct")),
                number(row.get("indirect")),
                list(row.get(ITEMS_KEY), LineageResponseConverter::node),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get(MAPPING_RULE_KEY)),
                strings(row.get(REASONS_KEY)),
                text(row.get("root")),
                text(row.get(SCOPE_KEY)),
                number(row.get(TOTAL_KEY)),
                bool(row.get(TRUNCATED_KEY)));
    }

    public static LineageAssociatedTablesDTO associatedTables(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageAssociatedTablesDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageAssociatedTablesDTO(
                text(row.get("distance_basis")),
                bool(row.get("excludes_root")),
                list(row.get(ITEMS_KEY), LineageResponseConverter::node),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get(MAPPING_RULE_KEY)),
                strings(row.get(REASONS_KEY)),
                text(row.get("root")),
                text(row.get(SCOPE_KEY)),
                associatedTablesSummary(row.get(SUMMARY_KEY)),
                number(row.get(TOTAL_KEY)),
                bool(row.get(TRUNCATED_KEY)));
    }

    public static LineageTablePathDTO tablePath(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageTablePathDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageTablePathDTO(
                bool(row.get(APPROXIMATION_KEY)),
                bool(row.get(BUSINESS_PROPAGATED_KEY)),
                text(row.get(BUSINESS_SCOPE_KEY)),
                businessTag(row.get(BUSINESS_SUMMARY_KEY)),
                text(row.get(BUSINESS_TAG_KEY)),
                number(row.get(DEPTH_KEY)),
                text(row.get(DIRECTION_KEY)),
                list(row.get(EDGES_KEY), LineageResponseConverter::edge),
                text(row.get(LEVEL_KEY)),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get(MAPPING_RULE_KEY)),
                list(row.get(NODES_KEY), LineageResponseConverter::node),
                strings(row.get("path")),
                text(row.get("path_kind")),
                bool(row.get("path_mode")),
                strings(row.get(REASONS_KEY)),
                text(row.get("root")),
                text(row.get(SCOPE_KEY)),
                text(row.get(TARGET_KEY)),
                number(row.get(TOTAL_EDGES_KEY)),
                bool(row.get(TRUNCATED_KEY)));
    }

    public static LineageEvidencePageDTO evidencePage(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageEvidencePageDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageEvidencePageDTO(
                number(row.get("direct_downstream")),
                number(row.get("direct_upstream")),
                number(row.get("internal")),
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::evidence)),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get("query")),
                text(row.get(SCOPE_KEY)),
                number(row.get("unfiltered_total")));
    }

    public static LineageDefinitionsPageDTO definitionsPage(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDefinitionsPageDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDefinitionsPageDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::definition)),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get("query")),
                number(row.get("unfiltered_total")));
    }

    public static PlainPage<LineageIssueDTO> issuesPage(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        Map<String, ?> row = object(value);
        return LineagePages.of(
                number(row.get(TOTAL_KEY)),
                number(row.get(OFFSET_KEY)),
                pageSize,
                list(row.get(ITEMS_KEY), LineageResponseConverter::issue));
    }

    public static LineageDocumentsDTO documents(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDocumentsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDocumentsDTO(
                number(row.get("all_total")),
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::document)),
                revision(row.get(REVISION_KEY)));
    }

    public static LineageDocumentDetailDTO documentDetail(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDocumentDetailDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDocumentDetailDTO(
                json(row.get("content")),
                text(row.get(DATASET_ID_KEY)),
                list(row.get(ISSUES_KEY), LineageResponseConverter::issue),
                document(row.get("manifest")));
    }

    public static LineageUploadLimitsDTO uploadLimits(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageUploadLimitsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageUploadLimitsDTO(
                number(row.get("expires_seconds")),
                number(row.get("max_batch_bytes")),
                number(row.get("max_file_bytes")),
                number(row.get("max_files")),
                number(row.get("max_sessions")),
                number(row.get("max_staged_bytes")));
    }

    public static LineageBusinessTagsDTO businessTags(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessTagsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessTagsDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::businessTag)),
                text(row.get("root")));
    }

    public static LineageBusinessGraphDTO businessGraph(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessGraphDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessGraphDTO(
                bool(row.get(APPROXIMATION_KEY)),
                strings(row.get(BOUNDARY_KEY)),
                text(row.get("business_certainty")),
                businessFilter(row.get("business_filter")),
                bool(row.get(BUSINESS_PROPAGATED_KEY)),
                text(row.get(BUSINESS_SCOPE_KEY)),
                businessTag(row.get(BUSINESS_SUMMARY_KEY)),
                text(row.get(BUSINESS_TAG_KEY)),
                bool(row.get("candidate_business")),
                text(row.get("deeper_upstream_scope")),
                number(row.get(DEPTH_KEY)),
                text(row.get(DIRECTION_KEY)),
                text(row.get("downstream_scope")),
                text(row.get("edge_scope")),
                list(row.get(EDGES_KEY), LineageResponseConverter::edge),
                text(row.get(LEVEL_KEY)),
                text(row.get(LINEAGE_VIEW_KEY)),
                text(row.get(MAPPING_RULE_KEY)),
                list(row.get(NODES_KEY), LineageResponseConverter::node),
                strings(row.get(REASONS_KEY)),
                text(row.get("root")),
                text(row.get(SCOPE_KEY)),
                bool(row.get("table_self_edges_hidden")),
                number(row.get(TOTAL_EDGES_KEY)),
                bool(row.get(TRUNCATED_KEY)));
    }

    public static LineageBusinessBranchesDTO businessBranches(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessBranchesDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessBranchesDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::businessBranch)),
                text(row.get("root")),
                text(row.get("tag")));
    }

    public static LineageBusinessEvidenceDTO businessEvidence(Object value, int pageSize) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessEvidenceDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessEvidenceDTO(
                LineagePages.of(
                        number(row.get(TOTAL_KEY)),
                        number(row.get(OFFSET_KEY)),
                        pageSize,
                        list(row.get(ITEMS_KEY), LineageResponseConverter::businessLabelEvidence)),
                text(row.get("root")),
                counts(row.get("status_counts")));
    }

    public static LineageJobStatusDTO jobStatus(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageJobStatusDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageJobStatusDTO(
                bool(row.get("dry_run")),
                number(row.get("elapsed_millis")),
                text(row.get("error")),
                strings(row.get("failed_files")),
                text(row.get(FILENAME_KEY)),
                number(row.get("finished_at")),
                text(row.get("id")),
                number(row.get("idle_millis")),
                list(row.get(ISSUES_KEY), LineageResponseConverter::issue),
                text(row.get("line")),
                text(row.get(MESSAGE_KEY)),
                text(row.get("operation")),
                text(row.get("phase")),
                number(row.get("phase_processed")),
                number(row.get("phase_total")),
                number(row.get("processed")),
                bool(row.get("reconcile_on_error")),
                writeResult(row.get("result")),
                number(row.get("started_at")),
                text(row.get(STATUS_KEY)),
                number(row.get(TOTAL_KEY)),
                number(row.get("updated_at")),
                bool(row.get("waiting_for_writer")));
    }

    public static LineageReassignmentPreviewDTO reassignmentPreview(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageReassignmentPreviewDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageReassignmentPreviewDTO(
                bool(row.get("can_apply")),
                number(row.get(CHANGED_KEY)),
                number(row.get("conflicts")),
                list(row.get(ITEMS_KEY), LineageResponseConverter::reassignmentItem),
                number(row.get("missing")),
                text(row.get("preview_token")),
                number(row.get("stale")),
                text(row.get("target_line")),
                number(row.get(TOTAL_KEY)),
                number(row.get("unchanged")));
    }

    public static LineageCatalogDTO catalog(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogDTO(
                json(row.get("content")),
                text(row.get(FINGERPRINT_KEY)),
                nameDictionarySummary(row.get("name_dictionary")),
                mappingSummary(row.get("table_mapping")),
                number(row.get(VERSION_KEY)));
    }

    public static LineageCatalogPreviewDTO catalogPreview(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogPreviewDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogPreviewDTO(
                bool(row.get(CHANGED_KEY)),
                catalogPreviewDiff(row.get("diff")),
                number(row.get("mapping_entries")),
                number(row.get("name_entries")),
                text(row.get("preview_token")),
                number(row.get(VERSION_KEY)));
    }

    public static LineageCatalogPublicationDTO catalogPublication(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogPublicationDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogPublicationDTO(
                bool(row.get(CHANGED_KEY)),
                catalogPreview(row.get("preview")),
                revision(row.get(REVISION_KEY)),
                number(row.get(VERSION_KEY)));
    }

    public static LineageWriteResultDTO writeResult(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageWriteResultDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageWriteResultDTO(
                number(row.get(ADDED_KEY)),
                number(row.get(CHANGED_KEY)),
                bool(row.get("dry_run")),
                number(row.get("elapsed_millis")),
                bool(row.get("graph_analysis_pending")),
                bool(row.get("graph_rebuilt")),
                number(row.get("input_count")),
                list(row.get(ISSUES_KEY), LineageResponseConverter::issue),
                number(row.get("issues_returned")),
                bool(row.get("recovered")),
                revision(row.get(REVISION_KEY)),
                number(row.get("skipped_empty")),
                strings(row.get("skipped_empty_files")),
                stats(row.get("stats")),
                text(row.get("stats_scope")),
                number(row.get("storage_schema_version")),
                text(row.get("target_line")),
                number(row.get("unchanged")),
                number(row.get(UPDATED_KEY)),
                text(row.get("validation_scope")));
    }

    public static LineageMappingBasisDTO mappingBasis(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingBasisDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingBasisDTO(
                text(row.get(CONFIGURATION_FINGERPRINT_KEY)),
                text(row.get(FINGERPRINT_KEY)),
                list(row.get("rows"), LineageResponseConverter::mappingBasisRow),
                text(row.get("rule")),
                text(row.get(STORAGE_SOURCE_KEY)),
                text(row.get("workbook")));
    }

    public static LineageBusinessLabelSourceDTO businessLabelSource(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessLabelSourceDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessLabelSourceDTO(
                text(row.get(DOCUMENT_KEY)), text(row.get("path")), text(row.get(TARGET_KEY)));
    }

    public static LineageSourceDTO source(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageSourceDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageSourceDTO(
                text(row.get("kind")),
                text(row.get("path")),
                text(row.get("ref")),
                text(row.get("value")));
    }

    public static LineageEvidenceDTO evidence(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageEvidenceDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageEvidenceDTO(
                text(row.get("source_chinese_name")),
                text(row.get("target_chinese_name")),
                text(row.get(BUSINESS_LINE_KEY)),
                text(row.get("derivation_id")),
                number(row.get(DERIVATION_INDEX_KEY)),
                text(row.get(DOCUMENT_KEY)),
                text(row.get("id")),
                json(row.get("logic")),
                bool(row.get("logic_inherited")),
                text(row.get("logic_path")),
                bool(row.get("mapping_applied")),
                mappingBasis(row.get("mapping_basis")),
                json(row.get("metadata")),
                text(row.get("original_source")),
                text(row.get(ORIGINAL_TARGET_KEY)),
                text(row.get("path")),
                text(row.get(SCRIPT_NAME_KEY)),
                text(row.get(SOURCE_KEY)),
                text(row.get("source_display_name")),
                number(row.get("source_index")),
                bool(row.get("source_mapping_pending")),
                sqlAnalysis(row.get("sql_analysis")),
                text(row.get(TARGET_KEY)),
                text(row.get("target_display_name")),
                bool(row.get("target_mapping_pending")),
                valueCorrection(row.get("value_lineage_correction")));
    }

    public static LineageUploadFileDTO uploadFile(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageUploadFileDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageUploadFileDTO(
                text(row.get(FILENAME_KEY)),
                number(row.get(INDEX_KEY)),
                number(row.get("last_modified")),
                text(row.get("sha256")),
                number(row.get("size")),
                bool(row.get(UPLOADED_KEY)));
    }

    public static LineageMappingSummaryDTO mappingSummary(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingSummaryDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingSummaryDTO(
                number(row.get("changed_sources")),
                text(row.get(CONFIGURATION_FINGERPRINT_KEY)),
                number(row.get("duplicate_targets")),
                text(row.get(FINGERPRINT_KEY)),
                number(row.get("identity_sources")),
                text(row.get("initialized_at")),
                counts(row.get("sheet_unique_source_counts")),
                number(row.get("sources_in_duplicate_targets")),
                text(row.get(STORAGE_SOURCE_KEY)),
                number(row.get("unique_sources")),
                text(row.get("workbook")));
    }

    public static LineageNameDictionarySummaryDTO nameDictionarySummary(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageNameDictionarySummaryDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageNameDictionarySummaryDTO(
                text(row.get(CONFIGURATION_FINGERPRINT_KEY)),
                number(row.get("entries")),
                number(row.get("fields")),
                text(row.get("initialized_at")),
                counts(row.get("source_type_counts")),
                jsonlist(row.get("sources")),
                text(row.get(STORAGE_SOURCE_KEY)),
                number(row.get(TABLES_KEY)));
    }

    public static LineageClusterStatusDTO clusterStatus(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageClusterStatusDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageClusterStatusDTO(
                number(row.get("check_age_millis")),
                bool(row.get("check_expired")),
                number(row.get("last_checked_at")),
                revision(row.get("loaded")),
                number(row.get("max_check_age_millis")),
                revision(row.get("observed")),
                text(row.get("readiness_reason")),
                bool(row.get("ready")),
                text(row.get("refresh_error")),
                bool(row.get("stale")));
    }

    public static LineageMappingConnectivityDTO mappingConnectivity(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingConnectivityDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingConnectivityDTO(
                number(row.get("business_tables")),
                number(row.get("grouped_tables")),
                number(row.get("matched_source_fields")),
                number(row.get("original_tables")),
                number(row.get("pending_fields")),
                counts(row.get("pending_reasons")),
                number(row.get("pending_source_tables")));
    }

    public static LineageLineDTO line(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageLineDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageLineDTO(
                number(row.get(COLUMNS_KEY)),
                number(row.get("documents")),
                text(row.get("id")),
                text(row.get("name")),
                number(row.get(TABLES_KEY)));
    }

    public static LineageSqlStatisticsDTO sqlStatistics(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageSqlStatisticsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageSqlStatisticsDTO(
                number(row.get(RELATIONS_KEY)),
                number(row.get("requires_review")),
                counts(row.get("statuses")));
    }

    public static LineageOriginalCountsDTO originalCounts(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageOriginalCountsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageOriginalCountsDTO(
                number(row.get(COLUMNS_KEY)),
                number(row.get(DERIVATIONS_KEY)),
                number(row.get("entities")),
                number(row.get(RELATIONS_KEY)),
                number(row.get(TABLES_KEY)));
    }

    public static LineageTableMappingDTO tableMapping(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageTableMappingDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageTableMappingDTO(
                text(row.get("source_application")),
                text(row.get("target_application")),
                bool(row.get(CHANGED_KEY)),
                number(row.get("mapped_source_count")),
                strings(row.get(SHEETS_KEY)),
                text(row.get(SOURCE_KEY)),
                text(row.get(TARGET_KEY)));
    }

    public static LineageMappingStatusItemDTO mappingStatusItem(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingStatusItemDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingStatusItemDTO(
                text(row.get("business_table")),
                text(row.get(MESSAGE_KEY)),
                text(row.get("node_id")),
                text(row.get("original_id")),
                text(row.get(REASON_KEY)),
                strings(row.get(SHEETS_KEY)),
                text(row.get(SOURCE_KEY)),
                text(row.get(TARGET_KEY)));
    }

    public static LineageMappingMemberDTO mappingMember(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingMemberDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingMemberDTO(
                bool(row.get("defined")),
                strings(row.get("defined_lines")),
                number(row.get(FIELD_COUNT_KEY)),
                text(row.get("id")),
                text(row.get("qualified_name")),
                strings(row.get("referenced_lines")));
    }

    public static LineageEdgeDTO edge(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageEdgeDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageEdgeDTO(
                number(row.get("business_direct_count")),
                bool(row.get("business_evidence_scoped")),
                number(row.get("business_inherited_count")),
                strings(row.get("business_lines")),
                number(row.get("business_match_count")),
                number(row.get("business_path_count")),
                number(row.get("evidence_count")),
                text(row.get("id")),
                number(row.get("mapping_evidence_count")),
                text(row.get(SOURCE_KEY)),
                text(row.get(TARGET_KEY)));
    }

    public static LineageBusinessTagDTO businessTag(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessTagDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessTagDTO(
                number(row.get("branch_count")),
                number(row.get("branches_without_sources")),
                number(row.get("candidate_branch_count")),
                number(row.get("evidence_count")),
                number(row.get(FIELD_COUNT_KEY)),
                text(row.get("name")),
                number(row.get("table_count")));
    }

    public static LineageAssociatedTablesSummaryDTO associatedTablesSummary(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageAssociatedTablesSummaryDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageAssociatedTablesSummaryDTO(
                directionSummary(row.get("downstream")), directionSummary(row.get("upstream")));
    }

    public static LineageDefinitionDTO definition(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDefinitionDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDefinitionDTO(
                text(row.get("target_chinese_name")),
                text(row.get("target_display_name")),
                text(row.get(BUSINESS_LINE_KEY)),
                text(row.get(DOCUMENT_KEY)),
                text(row.get("id")),
                number(row.get(INDEX_KEY)),
                bool(row.get("mapping_applied")),
                mappingBasis(row.get("mapping_basis")),
                json(row.get("metadata")),
                list(row.get("original_sources"), LineageResponseConverter::source),
                text(row.get(ORIGINAL_TARGET_KEY)),
                text(row.get(SCRIPT_NAME_KEY)),
                list(row.get("sources"), LineageResponseConverter::source),
                text(row.get(TARGET_KEY)),
                json(row.get("transform_logic")));
    }

    public static LineageIssueDTO issue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageIssueDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageIssueDTO(
                text(row.get("code")),
                json(row.get("data")),
                text(row.get(DOCUMENT_KEY)),
                text(row.get("location")),
                text(row.get(MESSAGE_KEY)),
                text(row.get("severity")));
    }

    public static LineageRevisionDTO revision(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageRevisionDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageRevisionDTO(
                number(row.get("catalogVersion")),
                number(row.get("documentRevision")),
                text(row.get("epoch")),
                text(row.get("publicationId")),
                number(row.get(REVISION_KEY)));
    }

    public static LineageDocumentDTO document(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDocumentDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDocumentDTO(
                text(row.get(APPLICATION_KEY)),
                text(row.get(SCHEMA_KEY)),
                text(row.get(DATASET_ID_KEY)),
                number(row.get(DERIVATIONS_KEY)),
                text(row.get(FILENAME_KEY)),
                text(row.get("hash")),
                number(row.get(ISSUES_KEY)),
                text(row.get("line")),
                text(row.get(SCRIPT_NAME_KEY)),
                text(row.get("updated_at")));
    }

    public static LineageBusinessFilterDTO businessFilter(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessFilterDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessFilterDTO(
                strings(row.get("constrained_targets")),
                number(row.get("max_proven_hops")),
                text(row.get("mode")),
                list(row.get("proofs"), LineageResponseConverter::businessProof),
                text(row.get(REASON_KEY)),
                text(row.get(STATUS_KEY)));
    }

    public static LineageBusinessBranchDTO businessBranch(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessBranchDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessBranchDTO(
                text(row.get(BUSINESS_LINE_KEY)),
                number(row.get(DERIVATION_INDEX_KEY)),
                text(row.get(DOCUMENT_KEY)),
                text(row.get("effective_label")),
                strings(row.get("label_issues")),
                text(row.get("label_method")),
                text(row.get("label_status")),
                list(row.get("label_values"), LineageResponseConverter::businessLabel),
                text(row.get(ORIGINAL_TARGET_KEY)),
                text(row.get("path")),
                text(row.get("raw_label")),
                number(row.get("source_count")),
                text(row.get(TARGET_KEY)));
    }

    public static LineageBusinessLabelEvidenceDTO businessLabelEvidence(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessLabelEvidenceDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessLabelEvidenceDTO(
                text(row.get(DOCUMENT_KEY)),
                strings(row.get(ISSUES_KEY)),
                text(row.get("kind")),
                list(row.get("labels"), LineageResponseConverter::businessLabel),
                text(row.get("method")),
                text(row.get("path")),
                text(row.get("raw_key")),
                text(row.get("raw_value")),
                number(row.get("source_count")),
                text(row.get("source_path")),
                text(row.get(STATUS_KEY)),
                text(row.get(TARGET_KEY)));
    }

    public static LineageReassignmentItemDTO reassignmentItem(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageReassignmentItemDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageReassignmentItemDTO(
                text(row.get(DATASET_ID_KEY)),
                text(row.get("destination_id")),
                text(row.get(FILENAME_KEY)),
                text(row.get("from_line")),
                text(row.get("hash")),
                text(row.get(REASON_KEY)),
                text(row.get(STATUS_KEY)),
                text(row.get("to_line")));
    }

    public static LineageCatalogPreviewDiffDTO catalogPreviewDiff(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogPreviewDiffDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogPreviewDiffDTO(
                catalogPreviewDiffMappings(row.get("mappings")),
                catalogPreviewDiffNames(row.get("names")),
                bool(row.get("sources_changed")));
    }

    public static LineageMappingBasisRowDTO mappingBasisRow(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageMappingBasisRowDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageMappingBasisRowDTO(
                text(row.get("field_status")),
                strings(row.get(SHEETS_KEY)),
                text(row.get(SOURCE_KEY)),
                text(row.get(TARGET_KEY)));
    }

    public static LineageValueCorrectionDTO valueCorrection(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageValueCorrectionDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageValueCorrectionDTO(
                text(row.get("intermediate_field")),
                strings(row.get("intermediate_fields")),
                text(row.get(MESSAGE_KEY)),
                text(row.get("projected_field")),
                text(row.get("source_path")),
                text(row.get("target_field")),
                text(row.get("target_path")),
                text(row.get("type")),
                strings(row.get("via_paths")));
    }

    public static LineageDirectionSummaryDTO directionSummary(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageDirectionSummaryDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageDirectionSummaryDTO(
                number(row.get("direct")),
                number(row.get("indirect")),
                number(row.get("max_distance")),
                number(row.get(TOTAL_KEY)),
                bool(row.get(TRUNCATED_KEY)));
    }

    public static LineageSqlAnalysisDTO sqlAnalysis(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageSqlAnalysisDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageSqlAnalysisDTO(
                text(row.get("dialect")),
                text(row.get(REASON_KEY)),
                bool(row.get("requires_review")),
                text(row.get(STATUS_KEY)),
                bool(row.get("supplies_target_value")));
    }

    public static LineageBusinessProofDTO businessProof(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessProofDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessProofDTO(
                number(row.get(DERIVATION_INDEX_KEY)),
                text(row.get(DOCUMENT_KEY)),
                text(row.get("label_field")),
                text(row.get("middle")),
                text(row.get("original_middle")),
                text(row.get("path")),
                text(row.get("root")),
                strings(row.get("selected_paths")),
                number(row.get("upstream_derivation_index")),
                text(row.get("upstream_document")));
    }

    public static LineageBusinessLabelDTO businessLabel(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageBusinessLabelDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageBusinessLabelDTO(
                strings(row.get("conditions")),
                list(row.get("evidence"), LineageResponseConverter::businessLabelSource),
                text(row.get("name")));
    }

    public static LineageCatalogPreviewDiffMappingsDTO catalogPreviewDiffMappings(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogPreviewDiffMappingsDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogPreviewDiffMappingsDTO(
                number(row.get(ADDED_KEY)),
                list(row.get("changes"), LineageResponseConverter::catalogChange),
                number(row.get("deleted")),
                number(row.get(UPDATED_KEY)));
    }

    public static LineageCatalogPreviewDiffNamesDTO catalogPreviewDiffNames(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogPreviewDiffNamesDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogPreviewDiffNamesDTO(
                number(row.get(ADDED_KEY)),
                list(row.get("changes"), LineageResponseConverter::catalogChange),
                number(row.get("deleted")),
                number(row.get(UPDATED_KEY)));
    }

    public static LineageCatalogChangeDTO catalogChange(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LineageCatalogChangeDTO typed) {
            return typed;
        }
        Map<String, ?> row = object(value);
        return new LineageCatalogChangeDTO(
                json(row.get("after")),
                json(row.get("before")),
                text(row.get("key")),
                text(row.get("operation")));
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static Long number(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Boolean bool(Object value) {
        return value == null ? null : (Boolean) value;
    }

    private static JsonNode json(Object value) {
        if (value == null) {
            return null;
        } else {
            if (value instanceof JsonNode node) {
                return node;
            } else {
                return JSON.valueToTree(value);
            }
        }
    }

    private static List<JsonNode> jsonlist(Object value) {
        return list(value, LineageResponseConverter::json);
    }

    private static List<String> strings(Object value) {
        return list(value, LineageResponseConverter::text);
    }

    private static <T> List<T> list(Object value, Function<Object, T> mapper) {
        return value == null ? null : ((Collection<?>) value).stream().map(mapper).toList();
    }

    private static Map<String, Long> counts(Object value) {
        if (value == null) {
            return null;
        }
        Map<String, Long> counts = new LinkedHashMap<>();
        object(value).forEach((key, count) -> counts.put(key, number(count)));
        return Collections.unmodifiableMap(counts);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> object(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, ?>) map;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (value instanceof DatabaseRevision revision) {
            fields.put("epoch", revision.epoch());
            fields.put(REVISION_KEY, revision.revision());
            fields.put("documentRevision", revision.documentRevision());
            fields.put("publicationId", revision.publicationId());
            fields.put("catalogVersion", revision.catalogVersion());
        } else if (value instanceof LineageIssue issue) {
            fields.put("code", issue.code());
            fields.put(MESSAGE_KEY, issue.message());
            fields.put(DOCUMENT_KEY, issue.document());
            fields.put("location", issue.location());
            fields.put("severity", issue.severity());
            fields.put("data", issue.data());
        } else if (value instanceof LineageSource source) {
            fields.put("kind", source.kind());
            fields.put("ref", source.ref());
            fields.put("value", source.value());
            fields.put("path", source.path());
        } else {
            throw new IllegalArgumentException(
                    "Unsupported internal response projection: " + value.getClass().getName());
        }
        return fields;
    }
}
