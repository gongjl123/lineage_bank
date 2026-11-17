package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** 单条字段定义响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDefinitionDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("target_chinese_name") String targetChineseName,
        @com.fasterxml.jackson.annotation.JsonAlias("target_display_name") String targetDisplayName,
        @com.fasterxml.jackson.annotation.JsonAlias("business_line") String businessLine,
        String document,
        String id,
        Long index,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_applied") Boolean mappingApplied,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_basis") LineageMappingBasisDTO mappingBasis,
        JsonNode metadata,
        @com.fasterxml.jackson.annotation.JsonAlias("original_sources") List<LineageSourceDTO> originalSources,
        @com.fasterxml.jackson.annotation.JsonAlias("original_target") String originalTarget,
        @com.fasterxml.jackson.annotation.JsonAlias("script_name") String scriptName,
        List<LineageSourceDTO> sources,
        String target,
        @com.fasterxml.jackson.annotation.JsonAlias("transform_logic") JsonNode transformLogic
) { }
