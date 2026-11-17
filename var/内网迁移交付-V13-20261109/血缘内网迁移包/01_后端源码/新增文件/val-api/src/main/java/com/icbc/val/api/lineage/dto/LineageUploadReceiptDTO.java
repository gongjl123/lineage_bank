package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 单文件上传回执响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageUploadReceiptDTO(
        @JsonProperty("index") Long index,
        @JsonProperty("sha256") String sha256,
        @JsonProperty("uploaded") Boolean uploaded
) { }
