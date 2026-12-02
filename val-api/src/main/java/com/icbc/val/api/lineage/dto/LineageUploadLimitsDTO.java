package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 上传资源限制响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageUploadLimitsDTO(
        @JsonAlias("expires_seconds") Long expiresSeconds,
        @JsonAlias("max_batch_bytes") Long maxBatchBytes,
        @JsonAlias("max_file_bytes") Long maxFileBytes,
        @JsonAlias("max_files") Long maxFiles,
        @JsonAlias("max_sessions") Long maxSessions,
        @JsonAlias("max_staged_bytes") Long maxStagedBytes
) { }
