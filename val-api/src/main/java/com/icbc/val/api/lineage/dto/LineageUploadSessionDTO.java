package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 上传会话及文件进度响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageUploadSessionDTO(
        @JsonProperty("application") String application,
        @JsonProperty("schema") String schema,
        @com.fasterxml.jackson.annotation.JsonAlias("catalog_version") Long catalogVersion,
        @JsonProperty("files") List<LineageUploadFileDTO> files,
        @JsonProperty("id") String id,
        @JsonProperty("ignored") Long ignored,
        @JsonInclude(JsonInclude.Include.ALWAYS) @JsonProperty("inflight") Long inflight,
        @JsonInclude(JsonInclude.Include.ALWAYS) @com.fasterxml.jackson.annotation.JsonAlias("job_id") String jobId,
        @JsonProperty("line") String line,
        @JsonProperty("received") Long received,
        @JsonProperty("status") String status,
        @JsonProperty("total") Long total,
        @com.fasterxml.jackson.annotation.JsonAlias("total_bytes") Long totalBytes,
        @JsonProperty("uploaded") Long uploaded,
        @com.fasterxml.jackson.annotation.JsonAlias("uploaded_bytes") Long uploadedBytes
) { }
