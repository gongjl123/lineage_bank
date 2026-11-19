package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.repository.LineageFileRepository;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 导入任务保存文件标识，上传内容由暂存仓储管理。 */
final class SharedFiles {
    private static final String APPLICATION_KEY = "application";

    private final LineageFileRepository contents;

    SharedFiles(LineageRepository repository) {
        this.contents = repository.fileContents();
    }

    List<Map<String, Object>> stage(List<ImportFile> files, String taskId, long maxBatchBytes) {
        if (files.size() > 5000) {
            throw new IllegalArgumentException("每批最多 5000 份文件。");
        }
        List<Map<String, Object>> manifest = new ArrayList<>();
        long bytes = 0;
        for (int index = 0; index < files.size(); index++) {
            ImportFile file = files.get(index);
            String key = file.storageKey();
            String hash = file.expectedSha256();
            long size;
            if (key == null) {
                try {
                    String text = file.readContent();
                    if (text == null) {
                        throw new IllegalArgumentException("请提供文件内容。");
                    }
                    byte[] content = text.getBytes(StandardCharsets.UTF_8);
                    size = content.length;
                    if (bytes + size > maxBatchBytes) {
                        throw new IllegalArgumentException("文件超过导入大小限制。");
                    }
                    key = "jobs/" + taskId + "/" + index;
                    contents.save("jobs", taskId, key, content);
                    hash = LineageDigestUtils.sha256(text);
                } catch (IOException failure) {
                    throw new IllegalStateException("无法暂存任务输入：" + file.filename(), failure);
                }
            } else {
                size = Objects.requireNonNull(file.expectedBytes(), "Missing staged file size");
            }
            bytes += size;
            if (size > 64L * 1024 * 1024 || bytes > maxBatchBytes) {
                throw new IllegalArgumentException("文件超过导入大小限制。");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("line", file.scopeKey());
            if (file.scope() != null) {
                item.put(APPLICATION_KEY, file.scope().application());
                item.put("schema", file.scope().schema());
                item.put("catalog_version", file.scope().catalogVersion());
            }
            item.put("filename", file.filename());
            if (file.decision() != null) {
                Map<String, Object> decision = new LinkedHashMap<>();
                decision.put("action", file.decision().action());
                decision.put("target_id", file.decision().targetId());
                decision.put("expected_hash", file.decision().expectedHash());
                decision.put("incoming_hash", file.decision().incomingHash());
                item.put("decision", decision);
            }
            item.put("storage_key", key);
            item.put("byte_size", size);
            item.put("sha256", hash);
            manifest.add(item);
        }
        return manifest;
    }

    @SuppressWarnings("unchecked")
    List<ImportFile> restore(List<Map<String, Object>> manifest) {
        List<ImportFile> files = new ArrayList<>();
        for (Map<String, Object> row : manifest) {
            String key = (String) row.get("storage_key");
            if (key == null) {
                throw new IllegalStateException("旧版本暂存任务需要重新上传。");
            }
            Map<String, String> decision = (Map<String, String>) row.get("decision");
            files.add(
                    new ImportFile(
                            row.get(APPLICATION_KEY) == null
                                    ? BusinessLine.from(String.valueOf(row.get("line")))
                                    : null,
                            String.valueOf(row.get("filename")),
                            null,
                            null,
                            row.get(APPLICATION_KEY) == null
                                    ? null
                                    : new ImportScope(
                                            String.valueOf(row.get(APPLICATION_KEY)),
                                            String.valueOf(row.get("schema")),
                                            ((Number) row.get("catalog_version")).longValue()),
                            decision == null
                                    ? null
                                    : new ImportDecision(
                                            decision.get("action"),
                                            decision.get("target_id"),
                                            decision.get("expected_hash"),
                                            decision.get("incoming_hash")),
                            (String) row.get("sha256"),
                            ((Number) row.get("byte_size")).longValue(),
                            key,
                            contents));
        }
        return List.copyOf(files);
    }

    void deleteTask(String id) {
        contents.deleteOwner("jobs", id);
    }
}
