package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** 单条字段定义响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDefinitionDTO(
        @JsonAlias("target_chinese_name") String targetChineseName,
        @JsonAlias("target_display_name") String targetDisplayName,
        @JsonAlias("business_line") String businessLine,
        String document,
        String id,
        Long index,
        @JsonAlias("mapping_applied") Boolean mappingApplied,
        @JsonAlias("mapping_basis") LineageMappingBasisDTO mappingBasis,
        JsonNode metadata,
        @JsonAlias("original_sources") List<LineageSourceDTO> originalSources,
        @JsonAlias("original_target") String originalTarget,
        @JsonAlias("script_name") String scriptName,
        List<LineageSourceDTO> sources,
        String target,
        @JsonAlias("transform_logic") JsonNode transformLogic
) { }
