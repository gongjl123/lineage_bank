package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 已发布数据版本响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageRevisionDTO(
        @JsonProperty("catalogVersion") Long catalogVersion,
        @JsonProperty("documentRevision") Long documentRevision,
        @JsonProperty("epoch") String epoch,
        @JsonProperty("publicationId") String publicationId,
        @JsonProperty("revision") Long revision
) { }
