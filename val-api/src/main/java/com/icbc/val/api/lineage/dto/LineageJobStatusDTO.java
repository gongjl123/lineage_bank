package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 异步任务状态和执行结果响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageJobStatusDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("dry_run") Boolean dryRun,
        @com.fasterxml.jackson.annotation.JsonAlias("elapsed_millis") Long elapsedMillis,
        @JsonProperty("error") String error,
        @com.fasterxml.jackson.annotation.JsonAlias("failed_files") List<String> failedFiles,
        @JsonProperty("filename") String filename,
        @com.fasterxml.jackson.annotation.JsonAlias("finished_at") Long finishedAt,
        @JsonProperty("id") String id,
        @com.fasterxml.jackson.annotation.JsonAlias("idle_millis") Long idleMillis,
        @JsonProperty("issues") List<LineageIssueDTO> issues,
        @JsonProperty("line") String line,
        @JsonProperty("message") String message,
        @JsonProperty("operation") String operation,
        @JsonProperty("phase") String phase,
        @com.fasterxml.jackson.annotation.JsonAlias("phase_processed") Long phaseProcessed,
        @com.fasterxml.jackson.annotation.JsonAlias("phase_total") Long phaseTotal,
        @JsonProperty("processed") Long processed,
        @com.fasterxml.jackson.annotation.JsonAlias("reconcile_on_error") Boolean reconcileOnError,
        @JsonProperty("result") LineageWriteResultDTO result,
        @com.fasterxml.jackson.annotation.JsonAlias("started_at") Long startedAt,
        @JsonProperty("status") String status,
        @JsonProperty("total") Long total,
        @com.fasterxml.jackson.annotation.JsonAlias("updated_at") Long updatedAt,
        @com.fasterxml.jackson.annotation.JsonAlias("waiting_for_writer") Boolean waitingForWriter
) { }
