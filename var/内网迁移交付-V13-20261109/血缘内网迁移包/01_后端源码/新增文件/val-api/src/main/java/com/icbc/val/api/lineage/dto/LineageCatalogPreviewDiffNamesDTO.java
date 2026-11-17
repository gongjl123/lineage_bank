package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 名称配置变更差异响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogPreviewDiffNamesDTO(
        @JsonProperty("added") Long added,
        @JsonProperty("changes") List<LineageCatalogChangeDTO> changes,
        @JsonProperty("deleted") Long deleted,
        @JsonProperty("updated") Long updated
) { }
