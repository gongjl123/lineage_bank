package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;

/** 归属更正的文档选择，包含 ID 和预览时的内容摘要，用于识别已过期的选择。 */
public record LineageDocumentSelectionParam(@JsonAlias("dataset_id") @NotBlank(message = "文档 ID 不能为空") String datasetId,
                                @NotBlank(message = "文档摘要不能为空") String hash) {
}
