package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record LineageUploadManifestParam(@NotEmpty(message = "上传文件清单不能为空") List<@Valid LineageUploadFileParam> documents, String application, String schema,
        @JsonAlias("catalog_version") Long catalogVersion) {
    public LineageUploadManifestParam(List<LineageUploadFileParam> documents) {
        this(documents, null, null, null);
    }
    public LineageUploadManifestParam {
        documents = documents == null ? List.of() : List.copyOf(documents);
    }
}
