package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 上传资源限制响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageUploadLimitsDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("expires_seconds") Long expiresSeconds,
        @com.fasterxml.jackson.annotation.JsonAlias("max_batch_bytes") Long maxBatchBytes,
        @com.fasterxml.jackson.annotation.JsonAlias("max_file_bytes") Long maxFileBytes,
        @com.fasterxml.jackson.annotation.JsonAlias("max_files") Long maxFiles,
        @com.fasterxml.jackson.annotation.JsonAlias("max_sessions") Long maxSessions,
        @com.fasterxml.jackson.annotation.JsonAlias("max_staged_bytes") Long maxStagedBytes
) { }
