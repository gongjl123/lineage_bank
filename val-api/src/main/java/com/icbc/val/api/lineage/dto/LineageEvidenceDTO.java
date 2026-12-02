package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** 单条加工依据响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageEvidenceDTO(
        @JsonAlias("source_chinese_name") String sourceChineseName,
        @JsonAlias("target_chinese_name") String targetChineseName,
        @JsonAlias("business_line") String businessLine,
        @JsonAlias("derivation_id") String derivationId,
        @JsonAlias("derivation_index") Long derivationIndex,
        String document,
        String id,
        JsonNode logic,
        @JsonAlias("logic_inherited") Boolean logicInherited,
        @JsonAlias("logic_path") String logicPath,
        @JsonAlias("mapping_applied") Boolean mappingApplied,
        @JsonAlias("mapping_basis") LineageMappingBasisDTO mappingBasis,
        JsonNode metadata,
        @JsonAlias("original_source") String originalSource,
        @JsonAlias("original_target") String originalTarget,
        String path,
        @JsonAlias("script_name") String scriptName,
        String source,
        @JsonAlias("source_display_name") String sourceDisplayName,
        @JsonAlias("source_index") Long sourceIndex,
        @JsonAlias("source_mapping_pending") Boolean sourceMappingPending,
        @JsonAlias("sql_analysis") LineageSqlAnalysisDTO sqlAnalysis,
        String target,
        @JsonAlias("target_display_name") String targetDisplayName,
        @JsonAlias("target_mapping_pending") Boolean targetMappingPending,
        @JsonAlias("value_lineage_correction") LineageValueCorrectionDTO valueLineageCorrection
) { }
