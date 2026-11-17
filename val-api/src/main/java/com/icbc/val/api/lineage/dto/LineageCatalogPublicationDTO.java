package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 目录发布结果响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageCatalogPublicationDTO(
        @JsonProperty("changed") Boolean changed,
        @JsonProperty("preview") LineageCatalogPreviewDTO preview,
        @JsonProperty("revision") LineageRevisionDTO revision,
        @JsonProperty("version") Long version
) { }
