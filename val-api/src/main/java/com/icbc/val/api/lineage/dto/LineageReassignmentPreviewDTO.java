package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 文档归属更正预览响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageReassignmentPreviewDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("can_apply") Boolean canApply,
        @JsonProperty("changed") Long changed,
        @JsonProperty("conflicts") Long conflicts,
        @JsonProperty("items") List<LineageReassignmentItemDTO> items,
        @JsonProperty("missing") Long missing,
        @com.fasterxml.jackson.annotation.JsonAlias("preview_token") String previewToken,
        @JsonProperty("stale") Long stale,
        @com.fasterxml.jackson.annotation.JsonAlias("target_line") String targetLine,
        @JsonProperty("total") Long total,
        @JsonProperty("unchanged") Long unchanged
) { }
