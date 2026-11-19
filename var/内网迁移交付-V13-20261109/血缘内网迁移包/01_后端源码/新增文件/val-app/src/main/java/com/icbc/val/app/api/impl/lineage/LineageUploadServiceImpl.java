package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.api.lineage.dto.LineageJobStatusDTO;
import com.icbc.val.api.lineage.dto.LineageJobSubmissionDTO;
import com.icbc.val.api.lineage.dto.LineageUploadCancellationDTO;
import com.icbc.val.api.lineage.dto.LineageUploadLimitsDTO;
import com.icbc.val.api.lineage.dto.LineageUploadReceiptDTO;
import com.icbc.val.api.lineage.dto.LineageUploadSessionDTO;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;

import com.icbc.val.api.lineage.LineageImportJobNotFoundException;
import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.api.lineage.LineageUploadService;
import com.icbc.val.api.lineage.param.LineageUploadFileParam;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportDecision;
import com.icbc.val.api.lineage.param.LineageImportDecisionParam;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.icbc.val.api.lineage.LineageUploadException.Status.CONFLICT;
import static com.icbc.val.api.lineage.LineageUploadException.Status.INTERNAL_SERVER_ERROR;
import static com.icbc.val.api.lineage.LineageUploadException.Status.NOT_FOUND;
import static com.icbc.val.api.lineage.LineageUploadException.Status.PAYLOAD_TOO_LARGE;

/** 基于数据库管理有资源上限的上传会话；文件暂存成功不等于业务数据已经提交。 */
@Service
public class LineageUploadServiceImpl implements LineageUploadService {

    private static final Logger LOG = LoggerFactory.getLogger(LineageUploadServiceImpl.class);
    private static final int MAX_FILES = 5000;
    private static final int MAX_SESSIONS = 4;
    private final com.icbc.val.domain.model.lineage.repository.LineageFileRepository contents;
    private final long maxFileBytes;
    private final long maxBatchBytes;
    private final long maxStagedBytes;
    private final long expiresSeconds;
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final LineageRepository repository;
    private final LineageImportJobService durableJobs;

    @Autowired
    public LineageUploadServiceImpl(
            @Value("${lineage.upload.max-file-mb:64}") long maxFileMb,
            @Value("${lineage.upload.max-batch-mb:512}") long maxBatchMb,
            @Value("${lineage.upload.max-staged-mb:1024}") long maxStagedMb,
            @Value("${lineage.upload.ttl-seconds:3600}") long expiresSeconds,
            LineageRepository repository,
            LineageImportJobService durableJobs) {
        this.repository =
                java.util.Objects.requireNonNull(
                        repository, "A durable upload repository is required");
        this.durableJobs =
                java.util.Objects.requireNonNull(durableJobs, "A durable job service is required");
        this.maxFileBytes = positive(maxFileMb, "max-file-mb") * 1024L * 1024L;
        this.maxBatchBytes = positive(maxBatchMb, "max-batch-mb") * 1024L * 1024L;
        this.maxStagedBytes = positive(maxStagedMb, "max-staged-mb") * 1024L * 1024L;
        this.expiresSeconds = positive(expiresSeconds, "ttl-seconds");
        this.contents = repository.fileContents();
    }

    @Override
    public synchronized LineageUploadLimitsDTO limits() {
        return LineageResponseConverter.uploadLimits(
                result(
                        "max_file_bytes",
                        maxFileBytes,
                        "max_batch_bytes",
                        maxBatchBytes,
                        "max_staged_bytes",
                        maxStagedBytes,
                        "max_files",
                        MAX_FILES,
                        "max_sessions",
                        MAX_SESSIONS,
                        "expires_seconds",
                        expiresSeconds));
    }

    @Override
    public synchronized LineageUploadSessionDTO create(
            List<LineageUploadFileParam> declarations, BusinessLine line) {
        return createInternal(declarations, line, null);
    }

    @Override
    public synchronized LineageUploadSessionDTO createScoped(
            List<LineageUploadFileParam> declarations, ImportScope scope) {
        return createInternal(declarations, null, java.util.Objects.requireNonNull(scope));
    }

    private LineageUploadSessionDTO createInternal(
            List<LineageUploadFileParam> declarations, BusinessLine line, ImportScope scope) {
        expire();
        if (declarations == null || declarations.isEmpty() || declarations.size() > MAX_FILES * 2) {
            throw new LineageUploadException("请提供文件清单，每批最多 5000 份有效 JSON。");
        }
        List<UploadFile> files = new ArrayList<>();
        java.util.Set<String> names = new java.util.HashSet<>();
        int ignored = 0;
        long totalBytes = 0;
        for (LineageUploadFileParam declaration : declarations) {
            String name = inputName(declaration.filename());
            if (ignoredPath(name)) {
                ignored++;
                continue;
            }
            if (declaration.size() < 0 || declaration.size() > maxFileBytes) {
                throw new LineageUploadException(
                        "文件 " + name + " 大小无效或超过单文件大小限制。", PAYLOAD_TOO_LARGE);
            }
            if (declaration.lastModified() < 0) {
                throw new LineageUploadException("文件修改时间格式错误。");
            }
            if (!names.add(name)) {
                throw new LineageUploadException("文件路径重复：" + name + "。请保留不同分片的相对路径。");
            }
            totalBytes += declaration.size();
            files.add(
                    new UploadFile(
                            files.size(), name, declaration.size(), declaration.lastModified()));
        }
        if (files.isEmpty()) {
            throw new LineageUploadException("所选文件均为 .ipynb_checkpoints 备份，已全部忽略。");
        }
        if (files.size() > MAX_FILES || totalBytes > maxBatchBytes) {
            throw new LineageUploadException("所选文件超过单批数量或总大小限制，请分批导入。", PAYLOAD_TOO_LARGE);
        }
        long activeBytes =
                sessions.values().stream()
                        .filter(Session::reserved)
                        .mapToLong(Session::totalBytes)
                        .sum();
        long activeSessions = sessions.values().stream().filter(Session::reserved).count();
        if (activeSessions >= MAX_SESSIONS) {
            throw new LineageUploadException("暂存中的导入批次较多，请完成或取消已有批次。", CONFLICT);
        }
        if (activeBytes + totalBytes > maxStagedBytes) {
            throw new LineageUploadException("服务器上传暂存额度不足，请先完成已有批次。", PAYLOAD_TOO_LARGE);
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        Session session = new Session(id, line, scope, files, totalBytes, ignored);
        try {
            session.persisted =
                    repository.createSharedRecord(
                            "uploads",
                            id,
                            data(session),
                            true,
                            totalBytes,
                            new LineageSharedRecordLimitsDO(
                                    expiresSeconds * 1000, MAX_SESSIONS, maxStagedBytes));
        } catch (IllegalStateException quota) {
            removeFiles(session);
            throw new LineageUploadException(quota.getMessage(), CONFLICT);
        }
        sessions.put(id, session);
        return LineageResponseConverter.uploadSession(status(session));
    }

    @Override
    public synchronized LineageUploadSessionDTO get(String id) {
        expire();
        Session session = required(id);
        reconcile(session);
        return LineageResponseConverter.uploadSession(status(required(id)));
    }

    @Override
    public LineageUploadReceiptDTO upload(
            String id, int index, InputStream input, long declaredLength) {
        Session session;
        UploadFile file;
        String storageKey;
        synchronized (this) {
            expire();
            session = required(id);
            if (!"uploading".equals(session.status) || session.inflight != null) {
                throw new LineageUploadException("当前批次正在处理或上传中，请稍后重试。", CONFLICT);
            }
            if (index < 0 || index >= session.files.size()) {
                throw new LineageUploadException("文件序号不存在。", NOT_FOUND);
            }
            file = session.files.get(index);
            if (file.uploaded) {
                throw new LineageUploadException("该文件已上传完成，请刷新上传进度。", CONFLICT);
            }
            if (declaredLength >= 0 && declaredLength != file.size) {
                throw new LineageUploadException("上传长度与文件清单不一致，请重新选择文件。");
            }
            session.inflight = index;
            session.uploadToken = UUID.randomUUID().toString().replace("-", "");
            session.received = 0;
            session.touched = Instant.now();
            save(session);
            storageKey = "uploads/" + session.id + "/" + index + "-" + session.uploadToken;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] content = copyBounded(input, file.size, digest, session, index);
            if (content.length != file.size) {
                throw new LineageUploadException("文件上传不完整，请重试当前文件。");
            }
            synchronized (this) {
                assertUploadOwner(session, index);
                contents.save("uploads", session.id, storageKey, content);
                file.storageKey = storageKey;
                file.uploaded = true;
                file.sha256 = HexFormat.of().formatHex(digest.digest());
                session.inflight = null;
                session.received = 0;
                session.touched = Instant.now();
                save(session);
                return LineageResponseConverter.uploadReceipt(
                        result("index", index, "uploaded", true, "sha256", file.sha256));
            }
        } catch (RuntimeException exception) {
            abort(session, index, storageKey);
            throw exception;
        } catch (IOException | NoSuchAlgorithmException exception) {
            abort(session, index, storageKey);
            throw new LineageUploadException("上传文件写入失败。", INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public synchronized LineageJobSubmissionDTO submit(
            String id,
            boolean dryRun,
            LineageImportJobService jobs,
            List<LineageImportDecisionParam> supplied) {
        expire();
        Session session = required(id);
        reconcile(session);
        session = required(id);
        Map<String, ImportDecision> decisions = new LinkedHashMap<>();
        for (UploadFile file : session.files) {
            decisions.put(file.filename, new ImportDecision(null, null, null, null));
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (LineageImportDecisionParam choice : supplied) {
            if (choice == null
                    || !decisions.containsKey(choice.filename())
                    || !seen.add(choice.filename())) {
                throw new LineageUploadException("处理选择包含未知或重复文件，请重新校验。");
            }
            decisions.put(
                    choice.filename(),
                    new ImportDecision(
                            choice.action(),
                            choice.targetId(),
                            choice.expectedHash(),
                            choice.incomingHash()));
        }
        if (!decisions.equals(session.decisions)) {
            if (List.of("processing", "submitting", "succeeded", "cancelled")
                    .contains(session.status)) {
                throw new LineageUploadException("当前批次正在处理或已结束，不能更改处理选择。", CONFLICT);
            }
            session.decisions = decisions;
            session.attempt++;
            if (session.status.equals("validated")) {
                session.status = "uploading";
            }
            save(session);
        }
        return submit(id, dryRun, jobs);
    }

    @Override
    public synchronized LineageJobSubmissionDTO submit(
            String id, boolean dryRun, LineageImportJobService jobs) {
        expire();
        return LineageResponseConverter.jobSubmission(durableSubmit(required(id), dryRun, jobs));
    }

    @Override
    public synchronized LineageUploadCancellationDTO cancel(String id) {
        Session session = required(id);
        reconcile(session);
        session = required(id);
        if ("processing".equals(session.status)
                || "submitting".equals(session.status)
                || session.inflight != null) {
            throw new LineageUploadException("后台正在校验或提交，请等待结果；关闭窗口不会中断任务。", CONFLICT);
        }
        session.status = "cancelled";
        closeSession(session);
        return LineageResponseConverter.uploadCancellation(result("id", id, "status", "cancelled"));
    }

    private byte[] copyBounded(
            InputStream input, long maximum, MessageDigest digest, Session session, int index)
            throws IOException {
        long total = 0;
        byte[] buffer = new byte[8192];
        try (var output = new java.io.ByteArrayOutputStream((int) maximum)) {
            int count;
            while ((count = input.read(buffer)) >= 0) {
                total += count;
                if (total > maximum) {
                    throw new LineageUploadException("文件实际大小超过清单声明，已停止上传。", PAYLOAD_TOO_LARGE);
                }
                output.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                synchronized (this) {
                    if (!Integer.valueOf(index).equals(session.inflight)) {
                        throw new LineageUploadException("上传已取消。", CONFLICT);
                    }
                    session.received = total;
                    session.touched = Instant.now();
                    if (System.nanoTime() - session.lastPersist > 1_000_000_000L) {
                        assertUploadOwner(session, index);
                        save(session);
                        session.lastPersist = System.nanoTime();
                    }
                }
            }
            return output.toByteArray();
        }
    }

    private synchronized void finish(String id, boolean dryRun, String outcome) {
        Session session = required(id);
        if (!List.of("processing", "submitting").contains(session.status)) {
            return;
        }
        if (session.jobId == null) {
            return;
        }
        LineageSharedRecordDO task = repository.sharedRecord("jobs", session.jobId);
        if (task == null || !List.of("succeeded", "failed").contains(task.data().get("status"))) {
            return;
        }
        outcome = String.valueOf(task.data().get("status"));
        dryRun = Boolean.TRUE.equals(task.data().get("dry_run"));
        if ("succeeded".equals(outcome)) {
            if (dryRun) {
                session.status = "validated";
            } else {
                session.status = "succeeded";
            }
        } else {
            session.status = "failed";
        }
        session.touched = Instant.now();
        if ("succeeded".equals(session.status)) {
            closeSession(session);
        } else {
            save(session);
        }
    }

    private synchronized void abort(Session session, int index, String storageKey) {
        try {
            sessions.remove(session.id);
            Session current = required(session.id);
            UploadFile file = current.files.get(index);
            // 提交响应丢失时，不能删除可能已经登记为上传成功的文件内容。
            if (file.uploaded && storageKey.equals(file.storageKey)) {
                return;
            }
            contents.delete(storageKey);
            if (!current.uploadToken.equals(session.uploadToken)) {
                return;
            }
            if (Integer.valueOf(index).equals(current.inflight)) {
                current.inflight = null;
                current.received = 0;
                current.touched = Instant.now();
                save(current);
            }
        } catch (RuntimeException failure) {
            LOG.warn("Upload state and staged input will be reconciled on retry", failure);
        }
    }

    private void expire() {
        for (LineageSharedRecordDO record : repository.sharedRecords("uploads", true, 100)) {
            try {
                Session session = required(record.id());
                reconcile(session);
                session = required(record.id());
                LineageSharedRecordDO current = session.persisted;
                if (session.inflight != null && current.readAt() - current.updatedAt() > 120000) {
                    session.inflight = null;
                    session.received = 0;
                    session.uploadToken = "";
                    save(session);
                }
                if (!List.of("processing", "submitting").contains(session.status)
                        && session.inflight == null
                        && current.expiresAt() > 0
                        && current.readAt() >= current.expiresAt()) {
                    session.status = "expired";
                    closeSession(session);
                }
            } catch (LineageUploadException concurrent) {
                // 扫描后，其他实例可能已删除过期记录或推进其状态。
                // 这类并发变化不应导致无关会话的创建、查询或上传请求失败。
                if (concurrent.status() != 404 && concurrent.status() != 409) {
                    throw concurrent;
                }
            }
        }
        sessions.entrySet().removeIf(entry -> !entry.getValue().reserved);
    }

    private Session required(String id) {
        if (id == null || !id.matches("[a-fA-F0-9]{32}")) {
            throw new LineageUploadException("上传会话不存在或已过期。", NOT_FOUND);
        }
        LineageSharedRecordDO record = repository.sharedRecord("uploads", id);
        if (record == null) {
            throw new LineageUploadException("上传会话不存在或已过期。", NOT_FOUND);
        }
        Session cached = sessions.get(id);
        if (cached == null || cached.persisted.version() != record.version()) {
            cached = restore(record);
            sessions.put(id, cached);
        } else {
            cached.persisted = record;
        }
        if ("expired".equals(cached.status)) {
            throw new LineageUploadException("上传会话不存在或已过期。", NOT_FOUND);
        }
        return cached;
    }

    private void save(Session session) {
        try {
            session.persisted =
                    repository.updateSharedRecord(
                            session.persisted,
                            data(session),
                            session.reserved,
                            session.reserved ? session.totalBytes : 0,
                            expiresSeconds * 1000);
            sessions.put(session.id, session);
        } catch (IllegalStateException changed) {
            throw new LineageUploadException("上传会话已由其他请求更新，请刷新后重试。", CONFLICT);
        }
    }

    private Map<String, Object> data(Session session) {
        Map<String, Object> data = status(session);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get("files");
        for (int index = 0; index < rows.size(); index++) {
            rows.get(index).put("storage_key", session.files.get(index).storageKey);
        }
        data.put("reserved", session.reserved);
        data.put("upload_token", session.uploadToken);
        data.put("attempt", session.attempt);
        data.put("dry_run", session.dryRun);
        data.put("cleanup_pending", session.cleanupPending);
        Map<String, Object> decisions = new LinkedHashMap<>();
        session.decisions.forEach(
                (name, choice) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("action", choice.action());
                    row.put("target_id", choice.targetId());
                    row.put("expected_hash", choice.expectedHash());
                    row.put("incoming_hash", choice.incomingHash());
                    decisions.put(name, row);
                });
        data.put("import_decisions", decisions);
        return data;
    }

    @SuppressWarnings("unchecked")
    private Session restore(LineageSharedRecordDO record) {
        Map<String, Object> data = record.data();
        List<UploadFile> files = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) data.get("files")) {
            UploadFile file =
                    new UploadFile(
                            ((Number) row.get("index")).intValue(),
                            String.valueOf(row.get("filename")),
                            ((Number) row.get("size")).longValue(),
                            ((Number) row.get("last_modified")).longValue());
            file.uploaded = Boolean.TRUE.equals(row.get("uploaded"));
            file.sha256 = String.valueOf(row.get("sha256"));
            file.storageKey = String.valueOf(row.get("storage_key"));
            files.add(file);
        }
        Session session =
                new Session(
                        record.id(),
                        data.get("application") == null
                                ? BusinessLine.from(String.valueOf(data.get("line")))
                                : null,
                        data.get("application") == null
                                ? null
                                : new ImportScope(
                                        String.valueOf(data.get("application")),
                                        String.valueOf(data.get("schema")),
                                        ((Number) data.get("catalog_version")).longValue()),
                        files,
                        ((Number) data.get("total_bytes")).longValue(),
                        ((Number) data.get("ignored")).intValue());
        session.status = String.valueOf(data.get("status"));
        session.jobId = data.get("job_id") == null ? null : String.valueOf(data.get("job_id"));
        session.inflight =
                data.get("inflight") == null ? null : ((Number) data.get("inflight")).intValue();
        session.received = ((Number) data.get("received")).longValue();
        session.reserved = Boolean.TRUE.equals(data.get("reserved"));
        session.uploadToken = String.valueOf(data.get("upload_token"));
        session.attempt = ((Number) data.get("attempt")).intValue();
        session.dryRun = Boolean.TRUE.equals(data.get("dry_run"));
        session.cleanupPending = Boolean.TRUE.equals(data.get("cleanup_pending"));
        Map<String, Map<String, String>> decisions =
                (Map<String, Map<String, String>>) data.getOrDefault("import_decisions", Map.of());
        decisions.forEach(
                (name, choice) ->
                        session.decisions.put(
                                name,
                                new ImportDecision(
                                        choice.get("action"),
                                        choice.get("target_id"),
                                        choice.get("expected_hash"),
                                        choice.get("incoming_hash"))));
        session.persisted = record;
        return session;
    }

    private void assertUploadOwner(Session session, int index) {
        Session current = required(session.id);
        if (!"uploading".equals(current.status)
                || !Integer.valueOf(index).equals(current.inflight)
                || !session.uploadToken.equals(current.uploadToken)) {
            throw new LineageUploadException("上传资格已变化，请刷新后重试。", CONFLICT);
        }
        session.persisted = current.persisted;
    }

    private Map<String, Object> durableSubmit(
            Session session, boolean dryRun, LineageImportJobService jobs) {
        if (("succeeded".equals(session.status) || "validated".equals(session.status))
                && dryRun == session.dryRun) {
            return result("id", session.jobId, "existing", true);
        }
        if (List.of("processing", "submitting").contains(session.status)) {
            if (session.dryRun != dryRun) {
                throw new LineageUploadException("请等待当前校验或导入完成后再提交下一步。", CONFLICT);
            }
            if ("submitting".equals(session.status)) {
                ensureSubmitted(session, jobs);
            }
            return result("id", session.jobId, "existing", true);
        }
        if (!List.of("uploading", "validated", "failed").contains(session.status)) {
            throw new LineageUploadException("该批次已完成或已取消，请新建上传批次。", CONFLICT);
        }
        if (session.inflight != null || session.files.stream().anyMatch(file -> !file.uploaded)) {
            throw new LineageUploadException("请先上传本批全部文件。", CONFLICT);
        }
        if ("failed".equals(session.status)) {
            session.attempt++;
        }
        session.dryRun = dryRun;
        session.jobId =
                com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(
                                session.id + ":" + dryRun + ":" + session.attempt)
                        .substring(0, 32);
        session.status = "submitting";
        save(session);
        ensureSubmitted(session, jobs);
        return result("id", session.jobId, "existing", false);
    }

    private void ensureSubmitted(Session session, LineageImportJobService jobs) {
        List<ImportFile> input =
                session.files.stream()
                        .map(
                                file ->
                                        new ImportFile(
                                                session.line,
                                                file.filename,
                                                null,
                                                null,
                                                session.scope,
                                                session.decisions.get(file.filename),
                                                file.sha256,
                                                file.size,
                                                file.storageKey,
                                                contents))
                        .toList();
        try {
            jobs.submitWithId(
                    session.jobId,
                    input,
                    session.dryRun,
                    outcome -> finish(session.id, session.dryRun, outcome));
        } catch (IllegalStateException failure) {
            LineageSharedRecordDO registered = repository.sharedRecord("jobs", session.jobId);
            if (registered == null) {
                session.status = "failed";
                save(session);
                throw new LineageUploadException(failure.getMessage(), CONFLICT);
            }
            if ("preparing".equals(registered.data().get("status"))) {
                throw new LineageUploadException("任务正在登记，请稍后重试。", CONFLICT);
            }
        }
        session.status = "processing";
        try {
            save(session);
        } catch (LineageUploadException race) {
            Session current = required(session.id);
            if (!session.jobId.equals(current.jobId)) {
                throw race;
            }
        }
    }

    private void reconcile(Session session) {
        if ("submitting".equals(session.status)) {
            ensureSubmitted(session, durableJobs);
        }
        if ("processing".equals(session.status)) {
            LineageJobStatusDTO task;
            try {
                task = durableJobs.get(session.jobId);
            } catch (LineageImportJobNotFoundException expired) {
                if (!session.dryRun && repository.committedRevision(session.jobId) != null) {
                    session.status = "succeeded";
                    closeSession(session);
                } else {
                    session.status = "failed";
                    save(session);
                }
                return;
            }
            if (List.of("succeeded", "failed").contains(task.status())) {
                finish(session.id, session.dryRun, task.status());
            }
        }
    }

    private void closeSession(Session session) {
        session.cleanupPending = true;
        Map<String, Object> closed = data(session);
        closed.put("reserved", false);
        session.persisted =
                repository.updateSharedRecord(
                        session.persisted, closed, false, 0, expiresSeconds * 1000);
        session.reserved = true;
        removeFiles(session);
        session.cleanupPending = false;
        save(session);
    }

    @Override
    public synchronized void scheduledCleanup() {
        try {
            expire();
            for (LineageSharedRecordDO record : repository.sharedRecords("uploads", false, 100)) {
                if (Boolean.TRUE.equals(record.data().get("cleanup_pending"))) {
                    closeSession(restore(record));
                }
            }
            for (LineageSharedRecordDO record : repository.expiredSharedRecords("uploads", 20)) {
                Session expired = restore(record);
                expired.reserved = true;
                removeFiles(expired);
                if (repository.deleteSharedRecord(record)) {
                    sessions.remove(record.id());
                }
            }
        } catch (RuntimeException failure) {
            LOG.warn("Upload cleanup will retry from durable state", failure);
        }
    }

    private Map<String, Object> status(Session session) {
        List<Map<String, Object>> fileRows =
                session.files.stream()
                        .map(
                                file ->
                                        result(
                                                "index",
                                                file.index,
                                                "filename",
                                                file.filename,
                                                "size",
                                                file.size,
                                                "last_modified",
                                                file.lastModified,
                                                "uploaded",
                                                file.uploaded,
                                                "sha256",
                                                file.sha256))
                        .toList();
        long uploadedBytes =
                session.files.stream()
                        .filter(file -> file.uploaded)
                        .mapToLong(file -> file.size)
                        .sum();
        long uploaded = session.files.stream().filter(file -> file.uploaded).count();
        return result(
                "id",
                session.id,
                "line",
                session.scope == null ? session.line.code() : session.scope.key(),
                "application",
                session.scope == null ? null : session.scope.application(),
                "schema",
                session.scope == null ? null : session.scope.schema(),
                "catalog_version",
                session.scope == null ? null : session.scope.catalogVersion(),
                "status",
                session.status,
                "total",
                session.files.size(),
                "total_bytes",
                session.totalBytes,
                "ignored",
                session.ignored,
                "job_id",
                session.jobId,
                "uploaded",
                uploaded,
                "uploaded_bytes",
                uploadedBytes,
                "received",
                session.received,
                "inflight",
                session.inflight,
                "files",
                fileRows);
    }

    private String inputName(String value) {
        String normalized = value == null ? "" : value.replace('\\', '/');
        if (normalized.isBlank()
                || normalized.length() > 400
                || normalized.startsWith("/")
                || normalized.contains(":")
                || normalized.endsWith("/")
                || !normalized.toLowerCase().endsWith(".json")) {
            throw new LineageUploadException("请提供目录内有效的 JSON 相对文件名，不能包含上级路径或盘符。");
        }
        for (String part : normalized.split("/", -1)) {
            if (part.isBlank()
                    || part.equals(".")
                    || part.equals("..")
                    || part.chars().anyMatch(character -> character < 32)) {
                throw new LineageUploadException("请提供目录内有效的 JSON 相对文件名，不能包含上级路径或盘符。");
            }
        }
        return normalized;
    }

    private boolean ignoredPath(String value) {
        return java.util.Arrays.stream(value.split("/"))
                .anyMatch(part -> part.equalsIgnoreCase(".ipynb_checkpoints"));
    }

    private void removeFiles(Session session) {
        if (session == null || !session.reserved) {
            return;
        }
        contents.deleteOwner("uploads", session.id);
        session.reserved = false;
    }

    @Override
    public synchronized void close() {
        // 关闭本实例时保留持久化文件和记录，供其他实例或重启后的工作线程继续处理。
        sessions.clear();
    }

    private static long positive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException("Upload setting must be positive: " + name);
        }
        return value;
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    private static final class UploadFile {
        private final int index;
        private final String filename;
        private final long size;
        private final long lastModified;
        private boolean uploaded;
        private String sha256 = "";
        private String storageKey;

        private UploadFile(int index, String filename, long size, long lastModified) {
            this.index = index;
            this.filename = filename;
            this.size = size;
            this.lastModified = lastModified;
            this.storageKey = index + ".json";
        }
    }

    private static final class Session {
        private final String id;
        private final BusinessLine line;
        private final ImportScope scope;
        private final List<UploadFile> files;
        private final long totalBytes;
        private final int ignored;
        private String status = "uploading";
        private Integer inflight;
        private long received;
        private boolean reserved = true;
        private Instant touched = Instant.now();
        private String jobId;
        private String uploadToken = "";
        private long lastPersist;
        private LineageSharedRecordDO persisted;
        private boolean dryRun;
        private int attempt;
        private boolean cleanupPending;
        private Map<String, ImportDecision> decisions = new LinkedHashMap<>();

        private Session(
                String id,
                BusinessLine line,
                ImportScope scope,
                List<UploadFile> files,
                long totalBytes,
                int ignored) {
            this.id = id;
            this.line = line;
            this.scope = scope;
            this.files = files;
            this.totalBytes = totalBytes;
            this.ignored = ignored;
        }

        private long totalBytes() {
            return totalBytes;
        }

        private boolean reserved() {
            return reserved;
        }
    }
}
