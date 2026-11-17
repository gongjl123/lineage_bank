package com.icbc.val.api.lineage.param;

import jakarta.validation.constraints.NotBlank;

public record LineageUploadFileParam(@NotBlank(message = "文件名不能为空") String filename, long size,
                             @com.fasterxml.jackson.annotation.JsonAlias("last_modified") long lastModified) { }
