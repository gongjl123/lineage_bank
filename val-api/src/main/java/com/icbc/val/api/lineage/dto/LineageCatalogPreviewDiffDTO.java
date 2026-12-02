package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 目录变更差异响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogPreviewDiffDTO(
        @JsonProperty("mappings") LineageCatalogPreviewDiffMappingsDTO mappings,
        @JsonProperty("names") LineageCatalogPreviewDiffNamesDTO names,
        @JsonAlias("sources_changed") Boolean sourcesChanged
) { }
