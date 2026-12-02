package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record LineageCatalogPublicationParam(@NotNull(message = "配置补丁不能为空") Map<String, Object> patch,
                          @JsonAlias("preview_token") @NotBlank(message = "请先预览配置变更") String previewToken) { }
