package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

/** 目录配置变化响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogChangeDTO(
        @JsonProperty("after") JsonNode after,
        @JsonProperty("before") JsonNode before,
        @JsonProperty("key") String key,
        @JsonProperty("operation") String operation
) { }
