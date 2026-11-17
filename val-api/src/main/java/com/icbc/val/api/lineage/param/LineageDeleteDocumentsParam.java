package com.icbc.val.api.lineage.param;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record LineageDeleteDocumentsParam(
        @NotEmpty(message = "请选择需要删除的文档") List<@NotBlank(message = "文档 ID 不能为空") String> ids) {
    public LineageDeleteDocumentsParam {
        ids = ids == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(ids));
    }
}
