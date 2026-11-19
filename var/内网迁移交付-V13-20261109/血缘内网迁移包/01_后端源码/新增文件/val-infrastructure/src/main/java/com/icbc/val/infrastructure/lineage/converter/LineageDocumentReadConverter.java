package com.icbc.val.infrastructure.lineage.converter;

import com.icbc.val.domain.model.lineage.LineageDocumentIdentityDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.infrastructure.entity.LineageStoredDocumentEntity;
import com.icbc.val.infrastructure.entity.LineageDocumentHashEntity;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.infrastructure.entity.LineageDocumentManifestEntity;
import com.icbc.val.infrastructure.entity.LineageDocumentContentEntity;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

/** 文档存储字段转换，列表转换不解析原文或整篇标准化文档。 */
public final class LineageDocumentReadConverter {
    private final ObjectMapper json = new ObjectMapper();

    public LineageProjectionRecordDO manifest(LineageDocumentManifestEntity row) {
        var result = new LinkedHashMap<String, Object>();
        result.put("application", row.application());
        result.put("schema", row.importSchema());
        result.put("dataset_id", row.id());
        result.put("line", row.line());
        result.put("filename", row.filename());
        result.put("hash", row.hash());
        result.put("script_name", row.scriptName());
        result.put("derivations", row.derivations());
        result.put("issues", row.issues());
        result.put(
                "updated_at",
                (row.updatedAt() == null ? Instant.EPOCH : row.updatedAt().toInstant()).toString());
        return new LineageProjectionRecordDO(row.id(), result);
    }

    public LineageProjectionRecordDO content(LineageDocumentContentEntity row, boolean original) {
        try {
            var content = json.readTree(row.data());
            if (content == null || !content.isObject()) {
                throw new IOException("Invalid document JSON");
            }
            var result = new LinkedHashMap<String, Object>();
            result.put("content", content);
            if (original) {
                result.put("dataset_id", row.id());
            } else {
                var issues =
                        json.readValue(row.issues(), new TypeReference<List<LineageIssue>>() {});
                if (issues == null
                        || !content.path("derivations").isArray()
                        || !content.path("metadata").isObject()) {
                    throw new IOException("Invalid normalized document");
                }
                var metadata = content.path("metadata");
                var manifest =
                        new LineageDocumentManifestEntity(
                                row.id(),
                                row.line(),
                                row.filename(),
                                row.hash(),
                                row.updatedAt(),
                                metadata.path("application").isNull()
                                                || metadata.path("application").isMissingNode()
                                        ? null
                                        : metadata.path("application").asText(),
                                metadata.path("import_schema").isNull()
                                                || metadata.path("import_schema").isMissingNode()
                                        ? null
                                        : metadata.path("import_schema").asText(),
                                content.path("scriptName").asText(),
                                content.path("derivations").size(),
                                issues.size());
                result.put("manifest", manifest(manifest).detail());
                result.put("issues", issues);
            }
            return new LineageProjectionRecordDO(row.id(), result);
        } catch (IOException | IllegalArgumentException failure) {
            throw new LineageStorageException(
                    "Cannot read persisted document: " + row.id(), failure);
        }
    }

    public LineageStoredDocumentDO stored(LineageStoredDocumentEntity row) {
        try {
            return LineageStoredDocumentDO.fromOriginalJson(
                    new LineageDocumentIdentityDO(row.id(), row.line(), row.filename(), row.hash()),
                    row.original(),
                    json.readValue(row.normalized(), LineageDocumentDO.class),
                    json.readValue(row.issues(), new TypeReference<List<LineageIssue>>() {}),
                    row.updatedAt() == null ? Instant.EPOCH : row.updatedAt().toInstant());
        } catch (IOException | IllegalArgumentException failure) {
            throw new LineageStorageException(
                    "Cannot read preparation document: " + row.id(), failure);
        }
    }

    public String fingerprint(List<LineageDocumentHashEntity> rows, String prefix) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            boolean first = prefix.isEmpty();
            if (!first) {
                digest.update(prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            for (var row :
                    rows.stream()
                            .sorted(java.util.Comparator.comparing(LineageDocumentHashEntity::id))
                            .toList()) {
                if (!first) {
                    digest.update((byte) '\n');
                }
                first = false;
                digest.update(
                        (row.id() + "\0" + row.hash())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JDK does not provide SHA-256", failure);
        }
    }
}
