package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/** 湖表映射配置摘要响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingSummaryDTO(
        @JsonAlias("changed_sources") Long changedSources,
        @JsonAlias("configuration_fingerprint") String configurationFingerprint,
        @JsonAlias("duplicate_targets") Long duplicateTargets,
        @JsonProperty("fingerprint") String fingerprint,
        @JsonAlias("identity_sources") Long identitySources,
        @JsonInclude(JsonInclude.Include.ALWAYS) @JsonAlias("initialized_at") String initializedAt,
        @JsonAlias("sheet_unique_source_counts") Map<String, Long> sheetUniqueSourceCounts,
        @JsonAlias("sources_in_duplicate_targets") Long sourcesInDuplicateTargets,
        @JsonAlias("storage_source") String storageSource,
        @JsonAlias("unique_sources") Long uniqueSources,
        @JsonProperty("workbook") String workbook
) { }
