package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 血缘连线响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageEdgeDTO(
        @JsonAlias("business_direct_count") Long businessDirectCount,
        @JsonAlias("business_evidence_scoped") Boolean businessEvidenceScoped,
        @JsonAlias("business_inherited_count") Long businessInheritedCount,
        @JsonAlias("business_lines") List<String> businessLines,
        @JsonAlias("business_match_count") Long businessMatchCount,
        @JsonAlias("business_path_count") Long businessPathCount,
        @JsonAlias("evidence_count") Long evidenceCount,
        String id,
        @JsonAlias("mapping_evidence_count") Long mappingEvidenceCount,
        String source,
        String target
) { }
