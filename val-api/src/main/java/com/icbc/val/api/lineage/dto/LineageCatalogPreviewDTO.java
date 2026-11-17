package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 目录发布预览响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogPreviewDTO(
        @JsonProperty("changed") Boolean changed,
        @JsonProperty("diff") LineageCatalogPreviewDiffDTO diff,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_entries") Long mappingEntries,
        @com.fasterxml.jackson.annotation.JsonAlias("name_entries") Long nameEntries,
        @com.fasterxml.jackson.annotation.JsonAlias("preview_token") String previewToken,
        @JsonProperty("version") Long version
) { }
