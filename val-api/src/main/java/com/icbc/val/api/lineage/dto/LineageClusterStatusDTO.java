package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 集群实例状态响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageClusterStatusDTO(
        @JsonAlias("check_age_millis") Long checkAgeMillis,
        @JsonAlias("check_expired") Boolean checkExpired,
        @JsonAlias("last_checked_at") Long lastCheckedAt,
        @JsonProperty("loaded") LineageRevisionDTO loaded,
        @JsonAlias("max_check_age_millis") Long maxCheckAgeMillis,
        @JsonProperty("observed") LineageRevisionDTO observed,
        @JsonAlias("readiness_reason") String readinessReason,
        @JsonProperty("ready") Boolean ready,
        @JsonAlias("refresh_error") String refreshError,
        @JsonProperty("stale") Boolean stale
) { }
