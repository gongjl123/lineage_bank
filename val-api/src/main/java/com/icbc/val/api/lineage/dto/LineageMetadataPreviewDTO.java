package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;


/** 元数据预览包含当前值、候选值及差异；正式发布必须带回本次 previewToken。 */
public record LineageMetadataPreviewDTO(@JsonAlias("preview_token") String previewToken,
        boolean changed, LineageMetadataDTO current, LineageMetadataDTO proposed,
        java.util.Map<String, Object> differences) { }
