package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;

public record LineageUploadFileParam(@NotBlank(message = "文件名不能为空") String filename, long size,
                             @JsonAlias("last_modified") long lastModified) { }
