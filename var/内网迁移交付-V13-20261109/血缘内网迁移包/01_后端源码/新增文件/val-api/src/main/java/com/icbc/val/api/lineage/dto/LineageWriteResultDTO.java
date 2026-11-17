package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 导入或变更执行结果响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageWriteResultDTO(
        @JsonProperty("added") Long added,
        @JsonProperty("changed") Long changed,
        @com.fasterxml.jackson.annotation.JsonAlias("dry_run") Boolean dryRun,
        @com.fasterxml.jackson.annotation.JsonAlias("elapsed_millis") Long elapsedMillis,
        @com.fasterxml.jackson.annotation.JsonAlias("graph_analysis_pending") Boolean graphAnalysisPending,
        @com.fasterxml.jackson.annotation.JsonAlias("graph_rebuilt") Boolean graphRebuilt,
        @com.fasterxml.jackson.annotation.JsonAlias("input_count") Long inputCount,
        @JsonProperty("issues") List<LineageIssueDTO> issues,
        @com.fasterxml.jackson.annotation.JsonAlias("issues_returned") Long issuesReturned,
        @JsonProperty("recovered") Boolean recovered,
        @JsonProperty("revision") LineageRevisionDTO revision,
        @com.fasterxml.jackson.annotation.JsonAlias("skipped_empty") Long skippedEmpty,
        @com.fasterxml.jackson.annotation.JsonAlias("skipped_empty_files") List<String> skippedEmptyFiles,
        @JsonProperty("stats") LineageStatsDTO stats,
        @com.fasterxml.jackson.annotation.JsonAlias("stats_scope") String statsScope,
        @com.fasterxml.jackson.annotation.JsonAlias("storage_schema_version") Long storageSchemaVersion,
        @com.fasterxml.jackson.annotation.JsonAlias("target_line") String targetLine,
        @JsonProperty("unchanged") Long unchanged,
        @JsonProperty("updated") Long updated,
        @com.fasterxml.jackson.annotation.JsonAlias("validation_scope") String validationScope
) { }
