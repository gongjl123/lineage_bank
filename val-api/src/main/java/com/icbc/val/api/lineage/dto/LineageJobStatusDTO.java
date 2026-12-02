package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 异步任务状态和执行结果响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageJobStatusDTO(
        @JsonAlias("dry_run") Boolean dryRun,
        @JsonAlias("elapsed_millis") Long elapsedMillis,
        @JsonProperty("error") String error,
        @JsonAlias("failed_files") List<String> failedFiles,
        @JsonProperty("filename") String filename,
        @JsonAlias("finished_at") Long finishedAt,
        @JsonProperty("id") String id,
        @JsonAlias("idle_millis") Long idleMillis,
        @JsonProperty("issues") List<LineageIssueDTO> issues,
        @JsonProperty("line") String line,
        @JsonProperty("message") String message,
        @JsonProperty("operation") String operation,
        @JsonProperty("phase") String phase,
        @JsonAlias("phase_processed") Long phaseProcessed,
        @JsonAlias("phase_total") Long phaseTotal,
        @JsonProperty("processed") Long processed,
        @JsonAlias("reconcile_on_error") Boolean reconcileOnError,
        @JsonProperty("result") LineageWriteResultDTO result,
        @JsonAlias("started_at") Long startedAt,
        @JsonProperty("status") String status,
        @JsonProperty("total") Long total,
        @JsonAlias("updated_at") Long updatedAt,
        @JsonAlias("waiting_for_writer") Boolean waitingForWriter
) { }
