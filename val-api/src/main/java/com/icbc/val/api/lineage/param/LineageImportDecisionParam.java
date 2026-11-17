package com.icbc.val.api.lineage.param;


/** 对上传文件提交处理决策时必须提供 filename，以便关联原文件。 */
public record LineageImportDecisionParam(String filename, String action,
        @com.fasterxml.jackson.annotation.JsonAlias("target_id") String targetId,
        @com.fasterxml.jackson.annotation.JsonAlias("expected_hash") String expectedHash,
        @com.fasterxml.jackson.annotation.JsonAlias("incoming_hash") String incomingHash) { }
