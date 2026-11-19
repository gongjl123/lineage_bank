package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.ImportDecision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.NormalizedDocument;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.common.exception.LineageDataValidationException;
import java.util.*;

/** 同名文件的处理选择只影响文档身份；最终保留的所有文档仍共同参与图构建。 */
final class ImportConflictResolver {
    record Selection(String id, String filename, boolean skip, Map<String, Object> conflict) {}

    Selection resolve(
            ImportFile file,
            NormalizedDocument incoming,
            String hash,
            String nativeId,
            Map<String, LineageStoredDocumentDO> proposed,
            Set<String> persisted,
            Index index) {
        ImportDecision choice = file.decision();
        validateChoice(file, hash);
        if ("skip".equals(choice.action())) {
            return new Selection(nativeId, file.filename(), true, null);
        }
        if ("update".equals(choice.action())) {
            return selectUpdate(file, choice, nativeId, proposed, persisted);
        }
        List<LineageStoredDocumentDO> matches = index.matches(file, nativeId);
        for (LineageStoredDocumentDO row : matches) {
            if (row.hash().equals(hash) || row.original().equals(incoming.original())) {
                return new Selection(row.id(), row.filename(), true, null);
            }
        }
        if ("add".equals(choice.action())) {
            String id =
                    file.scopeKey()
                            + ":independent:"
                            + LineageDigestUtils.sha256(
                                    incoming.document().datasetId() + "\0" + hash);
            return new Selection(id, file.filename(), false, null);
        }
        if (matches.isEmpty()) {
            return new Selection(nativeId, file.filename(), false, null);
        }
        List<Map<String, Object>> candidates = new ArrayList<>();
        Map<String, List<Derivation>> next = definitions(incoming.document());
        for (LineageStoredDocumentDO row : matches) {
            Map<String, List<Derivation>> previous = definitions(row.normalized());
            List<String> added =
                    next.keySet().stream()
                            .filter(key -> !previous.containsKey(key))
                            .sorted()
                            .toList();
            List<String> removed =
                    previous.keySet().stream()
                            .filter(key -> !next.containsKey(key))
                            .sorted()
                            .toList();
            long modified =
                    next.keySet().stream()
                            .filter(previous::containsKey)
                            .filter(key -> !next.get(key).equals(previous.get(key)))
                            .count();
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("id", row.id());
            value.put("hash", row.hash());
            value.put("filename", row.filename());
            value.put("script_name", row.normalized().scriptName());
            value.put("in_batch", !persisted.contains(row.id()));
            value.put("updated_at", row.updatedAt().toString());
            value.put("derivations", row.normalized().derivations().size());
            value.put("added_targets", added.size());
            value.put("removed_targets", removed.size());
            value.put("modified_targets", modified);
            value.put("added_examples", added.stream().limit(10).toList());
            value.put("removed_examples", removed.stream().limit(10).toList());
            candidates.add(value);
        }
        return new Selection(
                nativeId,
                file.filename(),
                false,
                Map.of(
                        "filename",
                        file.filename(),
                        "incoming_hash",
                        hash,
                        "derivations",
                        incoming.document().derivations().size(),
                        "candidates",
                        candidates));
    }

    private Selection selectUpdate(
            ImportFile file,
            ImportDecision choice,
            String nativeId,
            Map<String, LineageStoredDocumentDO> proposed,
            Set<String> persisted) {
        LineageStoredDocumentDO target =
                choice.targetId() == null ? null : proposed.get(choice.targetId());
        boolean currentTarget = target != null
                && persisted.contains(target.id())
                && target.line().equals(file.scopeKey());
        if (!currentTarget || !target.hash().equals(choice.expectedHash())
                || !sameCandidate(file, nativeId, target)) {
            throw failure(
                    "IMPORT_REVIEW_STALE", "选定文件已变化或不属于当前同名候选，请重新校验后选择。", file.filename());
        }
        return new Selection(target.id(), target.filename(), false, null);
    }

    private static boolean sameCandidate(
            ImportFile file, String nativeId, LineageStoredDocumentDO row) {
        return row.line().equals(file.scopeKey())
                && (basename(row.filename()).equals(basename(file.filename()))
                        || row.id().equals(nativeId));
    }

    /** 每批次按需建立一份元数据索引；明确的更新或跳过操作不扫描无关文档正文。 */
    static final class Index {
        private final Map<String, LineageStoredDocumentDO> proposed;
        private Map<List<String>, Set<String>> names;

        Index(Map<String, LineageStoredDocumentDO> proposed) {
            this.proposed = proposed;
        }

        void changed(LineageStoredDocumentDO before, LineageStoredDocumentDO after) {
            if (names == null) {
                return;
            }
            if (before != null) {
                var key = List.of(before.line(), basename(before.filename()));
                var ids = names.get(key);
                if (ids != null) {
                    ids.remove(before.id());
                    if (ids.isEmpty()) {
                        names.remove(key);
                    }
                }
            }
            if (after != null) {
                names.computeIfAbsent(
                                List.of(after.line(), basename(after.filename())),
                                ignored -> new LinkedHashSet<>())
                        .add(after.id());
            }
        }

        List<LineageStoredDocumentDO> matches(ImportFile file, String nativeId) {
            if (names == null) {
                names = new java.util.LinkedHashMap<>();
                for (var row : proposed.values()) {
                    changed(null, row);
                }
            }
            var same =
                    names.getOrDefault(
                            List.of(file.scopeKey(), basename(file.filename())), Set.of());
            if (same.size() > 200) {
                throw new LineagePublicationLimitException("同名文档候选超过 200 份，请缩小归属或先清理重复来源");
            }
            Set<String> ids = new LinkedHashSet<>(same);
            var nativeRow = proposed.get(nativeId);
            if (nativeRow != null && nativeRow.line().equals(file.scopeKey())) {
                ids.add(nativeId);
            }
            if (ids.size() > 200) {
                throw new LineagePublicationLimitException("同名文档候选超过 200 份，请缩小归属或先清理重复来源");
            }
            List<LineageStoredDocumentDO> rows = new java.util.ArrayList<>();
            for (String id : ids) {
                var row = proposed.get(id);
                if (row != null && sameCandidate(file, nativeId, row)) {
                    rows.add(row);
                }
            }
            return rows.stream().sorted(Comparator.comparing(LineageStoredDocumentDO::id)).toList();
        }
    }

    private static Map<String, List<Derivation>> definitions(LineageDocumentDO document) {
        Map<String, List<Derivation>> result = new LinkedHashMap<>();
        document.derivations()
                .forEach(
                        row ->
                                result.computeIfAbsent(
                                                row.target().toUpperCase(Locale.ROOT),
                                                ignored -> new ArrayList<>())
                                        .add(row));
        return result;
    }

    void validateChoice(ImportFile file, String hash) {
        if (!"review".equals(file.decision().action())
                && !hash.equals(file.decision().incomingHash())) {
            throw failure("IMPORT_REVIEW_STALE", "待导入文件与核对内容不一致，请重新校验。", file.filename());
        }
    }

    private static String basename(String value) {
        String normalized = value.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }

    private static LineageDataValidationException failure(
            String code, String message, String filename) {
        return new LineageDataValidationException(
                List.of(LineageIssue.of(code, message, filename, "", LineageIssue.Severity.ERROR)));
    }

    LineageIssue issue(List<Map<String, Object>> conflicts, boolean dryRun) {
        return new LineageIssue(
                "IMPORT_NAME_CONFLICT",
                "发现同名但内容不同的文件，请选择更新、新增独立来源或跳过。",
                null,
                "",
                dryRun ? LineageIssue.Severity.WARNING : LineageIssue.Severity.ERROR,
                Map.of("files", conflicts));
    }
}
