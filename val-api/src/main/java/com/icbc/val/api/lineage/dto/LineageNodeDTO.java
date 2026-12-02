package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** 血缘节点响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageNodeDTO(
        String application,
        String schema,
        @JsonAlias("table_name_status") String tableNameStatus,
        @JsonAlias("metadata_source") String metadataSource,
        @JsonAlias("name_missing") Boolean nameMissing,
        @JsonAlias("business_branch_count") Long businessBranchCount,
        @JsonAlias("business_evidence_count") Long businessEvidenceCount,
        @JsonAlias("business_field_count") Long businessFieldCount,
        @JsonAlias("business_match") Boolean businessMatch,
        @JsonAlias("chinese_name") String chineseName,
        Boolean cyclic,
        Boolean defined,
        @JsonAlias("defined_lines") List<String> definedLines,
        @JsonAlias("display_qualified_name") String displayQualifiedName,
        @JsonAlias("display_table") String displayTable,
        Long distance,
        @JsonAlias("downstream_count") Long downstreamCount,
        @JsonAlias("downstream_distance") LineageNullableFieldDTO<Long> downstreamDistance,
        @JsonAlias("field_count") Long fieldCount,
        String id,
        @JsonAlias("lineage_view") String lineageView,
        @JsonAlias("mapping_candidate") String mappingCandidate,
        @JsonAlias("mapping_changed") Boolean mappingChanged,
        @JsonAlias("mapping_configured") Boolean mappingConfigured,
        @JsonAlias("mapping_grouped") Boolean mappingGrouped,
        @JsonAlias("mapping_member_count") Long mappingMemberCount,
        @JsonAlias("mapping_members") List<LineageMappingMemberDTO> mappingMembers,
        @JsonAlias("mapping_message") String mappingMessage,
        @JsonAlias("mapping_pending") Boolean mappingPending,
        @JsonAlias("mapping_sheets") List<String> mappingSheets,
        @JsonAlias("mapping_status") String mappingStatus,
        @JsonAlias("multi_node_cycle") Boolean multiNodeCycle,
        String name,
        @JsonAlias("name_candidates") List<String> nameCandidates,
        @JsonAlias("name_dictionary_basis") List<JsonNode> nameDictionaryBasis,
        @JsonAlias("name_status") String nameStatus,
        String namespace,
        @JsonAlias("original_ids") List<String> originalIds,
        @JsonAlias("original_names") List<String> originalNames,
        @JsonAlias("original_qualified_name") String originalQualifiedName,
        @JsonAlias("original_table") String originalTable,
        @JsonAlias("parent_id") LineageNullableFieldDTO<String> parentId,
        @JsonAlias("pending_field_count") Long pendingFieldCount,
        LineageNullableFieldDTO<String> predecessor,
        @JsonAlias("qualified_name") String qualifiedName,
        @JsonAlias("referenced_lines") List<String> referencedLines,
        @JsonAlias("self_reference_count") Long selfReferenceCount,
        @JsonAlias("source_review_required") Boolean sourceReviewRequired,
        @JsonAlias("table_chinese_name") String tableChineseName,
        String type,
        Boolean unresolved,
        @JsonAlias("upstream_count") Long upstreamCount,
        @JsonAlias("upstream_distance") LineageNullableFieldDTO<Long> upstreamDistance
) { }
