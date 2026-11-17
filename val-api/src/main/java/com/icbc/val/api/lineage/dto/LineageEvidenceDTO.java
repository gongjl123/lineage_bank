package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** 单条加工依据响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageEvidenceDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("source_chinese_name") String sourceChineseName,
        @com.fasterxml.jackson.annotation.JsonAlias("target_chinese_name") String targetChineseName,
        @com.fasterxml.jackson.annotation.JsonAlias("business_line") String businessLine,
        @com.fasterxml.jackson.annotation.JsonAlias("derivation_id") String derivationId,
        @com.fasterxml.jackson.annotation.JsonAlias("derivation_index") Long derivationIndex,
        String document,
        String id,
        JsonNode logic,
        @com.fasterxml.jackson.annotation.JsonAlias("logic_inherited") Boolean logicInherited,
        @com.fasterxml.jackson.annotation.JsonAlias("logic_path") String logicPath,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_applied") Boolean mappingApplied,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_basis") LineageMappingBasisDTO mappingBasis,
        JsonNode metadata,
        @com.fasterxml.jackson.annotation.JsonAlias("original_source") String originalSource,
        @com.fasterxml.jackson.annotation.JsonAlias("original_target") String originalTarget,
        String path,
        @com.fasterxml.jackson.annotation.JsonAlias("script_name") String scriptName,
        String source,
        @com.fasterxml.jackson.annotation.JsonAlias("source_display_name") String sourceDisplayName,
        @com.fasterxml.jackson.annotation.JsonAlias("source_index") Long sourceIndex,
        @com.fasterxml.jackson.annotation.JsonAlias("source_mapping_pending") Boolean sourceMappingPending,
        @com.fasterxml.jackson.annotation.JsonAlias("sql_analysis") LineageSqlAnalysisDTO sqlAnalysis,
        String target,
        @com.fasterxml.jackson.annotation.JsonAlias("target_display_name") String targetDisplayName,
        @com.fasterxml.jackson.annotation.JsonAlias("target_mapping_pending") Boolean targetMappingPending,
        @com.fasterxml.jackson.annotation.JsonAlias("value_lineage_correction") LineageValueCorrectionDTO valueLineageCorrection
) { }
