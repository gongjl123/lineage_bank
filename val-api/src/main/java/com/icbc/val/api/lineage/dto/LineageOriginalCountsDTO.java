package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 映射前的原始图统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageOriginalCountsDTO(
        Long columns,
        Long derivations,
        Long entities,
        Long relations,
        Long tables
) { }
