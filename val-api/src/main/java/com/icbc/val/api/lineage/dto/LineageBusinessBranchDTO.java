package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 单条业务加工分支响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessBranchDTO(
        @JsonAlias("business_line") String businessLine,
        @JsonAlias("derivation_index") Long derivationIndex,
        String document,
        @JsonAlias("effective_label") String effectiveLabel,
        @JsonAlias("label_issues") List<String> labelIssues,
        @JsonAlias("label_method") String labelMethod,
        @JsonAlias("label_status") String labelStatus,
        @JsonAlias("label_values") List<LineageBusinessLabelDTO> labelValues,
        @JsonAlias("original_target") String originalTarget,
        String path,
        @JsonAlias("raw_label") String rawLabel,
        @JsonAlias("source_count") Long sourceCount,
        String target
) { }
