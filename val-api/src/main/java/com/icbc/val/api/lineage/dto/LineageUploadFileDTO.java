package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 上传文件状态响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageUploadFileDTO(
        @JsonProperty("filename") String filename,
        @JsonProperty("index") Long index,
        @JsonAlias("last_modified") Long lastModified,
        @JsonProperty("sha256") String sha256,
        @JsonProperty("size") Long size,
        @JsonProperty("uploaded") Boolean uploaded
) { }
