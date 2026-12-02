package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;


/** 对上传文件提交处理决策时必须提供 filename，以便关联原文件。 */
public record LineageImportDecisionParam(String filename, String action,
        @JsonAlias("target_id") String targetId,
        @JsonAlias("expected_hash") String expectedHash,
        @JsonAlias("incoming_hash") String incomingHash) { }
