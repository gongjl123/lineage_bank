package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 血缘连线响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageEdgeDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("business_direct_count") Long businessDirectCount,
        @com.fasterxml.jackson.annotation.JsonAlias("business_evidence_scoped") Boolean businessEvidenceScoped,
        @com.fasterxml.jackson.annotation.JsonAlias("business_inherited_count") Long businessInheritedCount,
        @com.fasterxml.jackson.annotation.JsonAlias("business_lines") List<String> businessLines,
        @com.fasterxml.jackson.annotation.JsonAlias("business_match_count") Long businessMatchCount,
        @com.fasterxml.jackson.annotation.JsonAlias("business_path_count") Long businessPathCount,
        @com.fasterxml.jackson.annotation.JsonAlias("evidence_count") Long evidenceCount,
        String id,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_evidence_count") Long mappingEvidenceCount,
        String source,
        String target
) { }
