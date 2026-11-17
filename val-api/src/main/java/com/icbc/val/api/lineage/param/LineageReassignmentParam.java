package com.icbc.val.api.lineage.param;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 文档归属更正请求；预览可不带令牌，正式提交使用校验分组要求 previewToken。 */
public record LineageReassignmentParam(
        @NotEmpty(message = "请选择需要更正的文档") List<@NotNull(message = "文档选择不能为空") @Valid LineageDocumentSelectionParam> documents,
        @com.fasterxml.jackson.annotation.JsonAlias("target_line") String targetLine,
        @com.fasterxml.jackson.annotation.JsonAlias("preview_token")
        @NotBlank(message = "请先预览条线更正", groups = LineageReassignmentSubmission.class) String previewToken, String application, String schema,
        @com.fasterxml.jackson.annotation.JsonAlias("catalog_version") Long catalogVersion) {
    public LineageReassignmentParam(List<LineageDocumentSelectionParam> documents, String targetLine, String previewToken) {
        this(documents, targetLine, previewToken, null, null, null);
    }
    public LineageReassignmentParam {
        documents = documents == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(documents));
    }
}
