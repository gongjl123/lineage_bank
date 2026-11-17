package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

/** 当前目录配置响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogDTO(
        @JsonProperty("content") JsonNode content,
        @JsonProperty("fingerprint") String fingerprint,
        @com.fasterxml.jackson.annotation.JsonAlias("name_dictionary") LineageNameDictionarySummaryDTO nameDictionary,
        @com.fasterxml.jackson.annotation.JsonAlias("table_mapping") LineageMappingSummaryDTO tableMapping,
        @JsonProperty("version") Long version
) { }
