package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.icbc.val.common.PlainPage;

/** 文档分页清单响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageDocumentsDTO(
        @JsonAlias("all_total") Long allTotal,
        PlainPage<LineageDocumentDTO> page,
        LineageRevisionDTO revision
) {
}
