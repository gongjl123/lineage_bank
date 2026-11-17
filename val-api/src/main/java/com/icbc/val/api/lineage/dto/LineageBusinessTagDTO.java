package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 单个业务标签的统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessTagDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("branch_count") Long branchCount,
        @com.fasterxml.jackson.annotation.JsonAlias("branches_without_sources") Long branchesWithoutSources,
        @com.fasterxml.jackson.annotation.JsonAlias("candidate_branch_count") Long candidateBranchCount,
        @com.fasterxml.jackson.annotation.JsonAlias("evidence_count") Long evidenceCount,
        @com.fasterxml.jackson.annotation.JsonAlias("field_count") Long fieldCount,
        String name,
        @com.fasterxml.jackson.annotation.JsonAlias("table_count") Long tableCount
) { }
