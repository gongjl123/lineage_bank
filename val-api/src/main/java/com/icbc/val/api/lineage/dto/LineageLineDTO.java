package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 业务条线统计项响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageLineDTO(
        Long columns,
        Long documents,
        String id,
        String name,
        Long tables
) { }
