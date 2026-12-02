package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/** 名称字典配置摘要响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageNameDictionarySummaryDTO(
        @JsonAlias("configuration_fingerprint") String configurationFingerprint,
        @JsonProperty("entries") Long entries,
        @JsonProperty("fields") Long fields,
        @JsonInclude(JsonInclude.Include.ALWAYS) @JsonAlias("initialized_at") String initializedAt,
        @JsonAlias("source_type_counts") Map<String, Long> sourceTypeCounts,
        @JsonProperty("sources") List<JsonNode> sources,
        @JsonAlias("storage_source") String storageSource,
        @JsonProperty("tables") Long tables
) { }
