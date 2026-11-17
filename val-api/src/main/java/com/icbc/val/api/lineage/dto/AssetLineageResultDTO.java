package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 请求成功也可能未匹配或匹配多张表；只有资产身份唯一时才返回 data。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AssetLineageResultDTO<T>(AssetLineageResolutionDTO resolution, T data) { }
