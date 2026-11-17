package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 单条业务加工分支响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessBranchDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("business_line") String businessLine,
        @com.fasterxml.jackson.annotation.JsonAlias("derivation_index") Long derivationIndex,
        String document,
        @com.fasterxml.jackson.annotation.JsonAlias("effective_label") String effectiveLabel,
        @com.fasterxml.jackson.annotation.JsonAlias("label_issues") List<String> labelIssues,
        @com.fasterxml.jackson.annotation.JsonAlias("label_method") String labelMethod,
        @com.fasterxml.jackson.annotation.JsonAlias("label_status") String labelStatus,
        @com.fasterxml.jackson.annotation.JsonAlias("label_values") List<LineageBusinessLabelDTO> labelValues,
        @com.fasterxml.jackson.annotation.JsonAlias("original_target") String originalTarget,
        String path,
        @com.fasterxml.jackson.annotation.JsonAlias("raw_label") String rawLabel,
        @com.fasterxml.jackson.annotation.JsonAlias("source_count") Long sourceCount,
        String target
) { }
