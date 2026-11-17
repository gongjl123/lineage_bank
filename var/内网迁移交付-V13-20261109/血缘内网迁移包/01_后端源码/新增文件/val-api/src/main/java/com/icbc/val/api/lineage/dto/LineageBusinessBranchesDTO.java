package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.icbc.val.common.PlainPage;

/** 业务加工分支分页响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessBranchesDTO(
        PlainPage<LineageBusinessBranchDTO> page,
        String root,
        String tag
) {
}
