package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/** 湖表映射配置摘要响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingSummaryDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("changed_sources") Long changedSources,
        @com.fasterxml.jackson.annotation.JsonAlias("configuration_fingerprint") String configurationFingerprint,
        @com.fasterxml.jackson.annotation.JsonAlias("duplicate_targets") Long duplicateTargets,
        @JsonProperty("fingerprint") String fingerprint,
        @com.fasterxml.jackson.annotation.JsonAlias("identity_sources") Long identitySources,
        @JsonInclude(JsonInclude.Include.ALWAYS) @com.fasterxml.jackson.annotation.JsonAlias("initialized_at") String initializedAt,
        @com.fasterxml.jackson.annotation.JsonAlias("sheet_unique_source_counts") Map<String, Long> sheetUniqueSourceCounts,
        @com.fasterxml.jackson.annotation.JsonAlias("sources_in_duplicate_targets") Long sourcesInDuplicateTargets,
        @com.fasterxml.jackson.annotation.JsonAlias("storage_source") String storageSource,
        @com.fasterxml.jackson.annotation.JsonAlias("unique_sources") Long uniqueSources,
        @JsonProperty("workbook") String workbook
) { }
