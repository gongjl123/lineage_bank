package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 导入或变更执行结果响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageWriteResultDTO(
        @JsonProperty("added") Long added,
        @JsonProperty("changed") Long changed,
        @JsonAlias("dry_run") Boolean dryRun,
        @JsonAlias("elapsed_millis") Long elapsedMillis,
        @JsonAlias("graph_analysis_pending") Boolean graphAnalysisPending,
        @JsonAlias("graph_rebuilt") Boolean graphRebuilt,
        @JsonAlias("input_count") Long inputCount,
        @JsonProperty("issues") List<LineageIssueDTO> issues,
        @JsonAlias("issues_returned") Long issuesReturned,
        @JsonProperty("recovered") Boolean recovered,
        @JsonProperty("revision") LineageRevisionDTO revision,
        @JsonAlias("skipped_empty") Long skippedEmpty,
        @JsonAlias("skipped_empty_files") List<String> skippedEmptyFiles,
        @JsonProperty("stats") LineageStatsDTO stats,
        @JsonAlias("stats_scope") String statsScope,
        @JsonAlias("storage_schema_version") Long storageSchemaVersion,
        @JsonAlias("target_line") String targetLine,
        @JsonProperty("unchanged") Long unchanged,
        @JsonProperty("updated") Long updated,
        @JsonAlias("validation_scope") String validationScope
) { }
