package com.icbc.val.domain.model.lineage;

import com.fasterxml.jackson.databind.JsonNode;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import java.util.List;

/** 单份文档的解析结果，同时保留原始 JSON、规范化模型、请求条线和校验问题。 */
public record NormalizedDocument(
        String filename,
        BusinessLine requestedLine,
        JsonNode original,
        LineageDocumentDO document,
        List<LineageIssue> issues) {

    public NormalizedDocument {
        issues = List.copyOf(issues);
    }
}
