package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog;
import com.icbc.val.domain.model.lineage.catalog.QualifiedReference;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;

/** 仅指定应用时可从文档解析唯一目标 schema；存在多个目标 schema 时保持为空。 */
public record ImportScope(String application, String schema, long catalogVersion) {
    public ImportScope {
        application = DqcMetadataCatalog.application(application);
        schema = schema == null || schema.isBlank() ? "" : QualifiedReference.identifier(schema);
        if (catalogVersion < 0) {
            throw new IllegalArgumentException("目录版本不能小于零");
        }
    }

    public String key() {
        return "scope_" + LineageDigestUtils.sha256(application + "\0" + schema);
    }
}
