package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 单个业务标签的统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessTagDTO(
        @JsonAlias("branch_count") Long branchCount,
        @JsonAlias("branches_without_sources") Long branchesWithoutSources,
        @JsonAlias("candidate_branch_count") Long candidateBranchCount,
        @JsonAlias("evidence_count") Long evidenceCount,
        @JsonAlias("field_count") Long fieldCount,
        String name,
        @JsonAlias("table_count") Long tableCount
) { }
