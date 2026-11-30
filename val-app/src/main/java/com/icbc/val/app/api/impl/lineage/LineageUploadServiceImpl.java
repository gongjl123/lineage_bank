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
import com.icbc.val.api.lineage.param.LineageUploadPart;
import com.icbc.val.common.exception.LineageDataValidationException;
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
    private static final String EXPIRED_SESSION_MESSAGE = "上传会话不存在或已过期。";
    private static final String APPLICATION_KEY = "application";
    private static final String CLEANUP_PENDING_KEY = "cleanup_pending";
    private static final String DRY_RUN_KEY = "dry_run";
    private static final String EXISTING_KEY = "existing";
    private static final String FILES_KEY = "files";
    private static final String INDEX_KEY = "index";
    private static final String INFLIGHT_KEY = "inflight";
    private static final String JOB_ID_KEY = "job_id";
    private static final String RESERVED_KEY = "reserved";
    private static final String SHA256_KEY = "sha256";
    private static final String STATUS_CANCELLED = "cancelled";
    private static final String STATUS_FAILED = "failed";
    private static final String STATUS_KEY = "status";
    private static final String STATUS_PROCESSING = "processing";
    private static final String STATUS_SUBMITTING = "submitting";
    private static final String STATUS_SUCCEEDED = "succeeded";
    private static final String STATUS_UPLOADING = "uploading";
    private static final String STATUS_VALIDATED = "validated";
    private static final String UPLOADED_KEY = "uploaded";
    private static final String UPLOADS_DIRECTORY = "uploads";
    private static final long BATCH_PROGRESS_INTERVAL_NANOS = 10_000_000_000L;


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
            validateDeclaration(declaration, name, names);
            totalBytes += declaration.size();
            files.add(
                    new UploadFile(
                            files.size(), name, declaration.size(), declaration.lastModified()));
        }
        checkUploadCapacity(files, totalBytes);
        String id = UUID.randomUUID().toString().replace("-", "");
        Session session = new Session(id, line, scope, files, totalBytes, ignored);
        try {
            session.persisted =
                    repository.createSharedRecord(
                            UPLOADS_DIRECTORY,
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

    private void checkUploadCapacity(List<UploadFile> files, long totalBytes) {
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
    }

    private void validateDeclaration(
            LineageUploadFileParam declaration,
            String name,
            java.util.Set<String> names) {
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
            if (!STATUS_UPLOADING.equals(session.status) || session.inflight != null) {
                throw new LineageUploadException("当前批次正在处理或上传中，请稍后重试。", CONFLICT);
            }
            file = pendingFile(session, index, declaredLength);
            session.inflight = index;
            session.uploadToken = UUID.randomUUID().toString().replace("-", "");
            session.received = 0;
            session.touched = Instant.now();
            save(session);
            storageKey = "uploads/" + session.id + "/" + index + "-" + session.uploadToken;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] content =
                    copyBounded(input, file.size, digest, session, index, false);
            if (content.length != file.size) {
                throw new LineageUploadException("文件上传不完整，请重试当前文件。");
            }
            synchronized (this) {
                assertUploadOwner(session, index);
                contents.save(UPLOADS_DIRECTORY, session.id, storageKey, content);
                file.storageKey = storageKey;
                file.uploaded = true;
                file.sha256 = HexFormat.of().formatHex(digest.digest());
                session.inflight = null;
                session.received = 0;
                session.touched = Instant.now();
                save(session);
                return LineageResponseConverter.uploadReceipt(
                        result(INDEX_KEY, index, UPLOADED_KEY, true, SHA256_KEY, file.sha256));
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
    public void uploadBatch(String id, List<LineageUploadPart> parts) {
        if (parts == null || parts.isEmpty()) {
            throw new LineageUploadException("上传组不能为空。");
        }
        Session session = beginBatch(id, parts.get(0));
        List<UploadFile> attempted = new ArrayList<>();
        try {
            for (LineageUploadPart part : parts) {
                if (part == null) {
                    throw new LineageUploadException("上传组包含无效的文件。");
                }
                UploadFile file = pendingFile(session, part.index(), part.declaredLength());
                session.inflight = file.index;
                session.received = 0;
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] content;
                try (InputStream input = part.input().open()) {
                    content = copyBounded(input, file.size, digest, session, file.index, true);
                }
                if (content.length != file.size) {
                    throw new LineageUploadException("文件上传不完整，请重试当前文件。");
                }
                file.storageKey = "uploads/" + id + "/" + file.index + "-" + session.uploadToken;
                attempted.add(file);
                contents.save(UPLOADS_DIRECTORY, id, file.storageKey, content);
                file.sha256 = HexFormat.of().formatHex(digest.digest());
                file.uploaded = true;
                session.received = 0;
                if (System.nanoTime() - session.lastPersist > BATCH_PROGRESS_INTERVAL_NANOS) {
                    checkpointBatch(session);
                }
            }
            finishBatch(session);
        } catch (RuntimeException exception) {
            recoverBatch(session, attempted);
            throw exception;
        } catch (IOException | NoSuchAlgorithmException exception) {
            recoverBatch(session, attempted);
            throw new LineageUploadException("上传文件写入失败。", INTERNAL_SERVER_ERROR);
        }
    }

    private synchronized Session beginBatch(String id, LineageUploadPart first) {
        expire();
        Session session = restore(required(id).persisted);
        if (!STATUS_UPLOADING.equals(session.status) || session.inflight != null) {
            throw new LineageUploadException("当前批次正在处理或上传中，请稍后重试。", CONFLICT);
        }
        if (first == null) {
            throw new LineageUploadException("上传组包含无效的文件。");
        }
        session.inflight = pendingFile(session, first.index(), first.declaredLength()).index;
        session.uploadToken = UUID.randomUUID().toString().replace("-", "");
        checkpointBatch(session);
        return session;
    }

    private UploadFile pendingFile(Session session, int index, long declaredLength) {
        if (index < 0 || index >= session.files.size()) {
            throw new LineageUploadException("文件序号不存在。", NOT_FOUND);
        }
        UploadFile file = session.files.get(index);
        if (file.uploaded) {
            throw new LineageUploadException("该文件已上传完成，请刷新上传进度。", CONFLICT);
        }
        if (declaredLength >= 0 && declaredLength != file.size) {
            throw new LineageUploadException("上传长度与文件清单不一致，请重新选择文件。");
        }
        return file;
    }

    private synchronized void checkpointBatch(Session session) {
        session.touched = Instant.now();
        try {
            save(session);
            session.lastPersist = System.nanoTime();
        } finally {
            sessions.remove(session.id);
        }
    }

    private void finishBatch(Session session) {
        session.inflight = null;
        session.received = 0;
        checkpointBatch(session);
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
            if (List.of(STATUS_PROCESSING, STATUS_SUBMITTING, STATUS_SUCCEEDED, STATUS_CANCELLED)
                    .contains(session.status)) {
                throw new LineageUploadException("当前批次正在处理或已结束，不能更改处理选择。", CONFLICT);
            }
            session.decisions = decisions;
            session.attempt++;
            if (STATUS_VALIDATED.equals(session.status)) {
                session.status = STATUS_UPLOADING;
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
        if (STATUS_PROCESSING.equals(session.status)
                || STATUS_SUBMITTING.equals(session.status)
                || session.inflight != null) {
            throw new LineageUploadException("后台正在校验或提交，请等待结果；关闭窗口不会中断任务。", CONFLICT);
        }
        session.status = STATUS_CANCELLED;
        closeSession(session);
        return LineageResponseConverter.uploadCancellation(result("id", id, STATUS_KEY, STATUS_CANCELLED));
    }

    private byte[] copyBounded(
            InputStream input,
            long maximum,
            MessageDigest digest,
            Session session,
            int index,
            boolean batch)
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
                    long elapsed = System.nanoTime() - session.lastPersist;
                    if (batch && elapsed > BATCH_PROGRESS_INTERVAL_NANOS) {
                        checkpointBatch(session);
                    } else if (!batch && elapsed > 1_000_000_000L) {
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
        if (!List.of(STATUS_PROCESSING, STATUS_SUBMITTING).contains(session.status)) {
            return;
        }
        if (session.jobId == null) {
            return;
        }
        LineageSharedRecordDO task = repository.sharedRecord("jobs", session.jobId);
        if (task == null || !List.of(STATUS_SUCCEEDED, STATUS_FAILED).contains(task.data().get(STATUS_KEY))) {
            return;
        }
        outcome = String.valueOf(task.data().get(STATUS_KEY));
        dryRun = Boolean.TRUE.equals(task.data().get(DRY_RUN_KEY));
        if (STATUS_SUCCEEDED.equals(outcome)) {
            if (dryRun) {
                session.status = STATUS_VALIDATED;
            } else {
                session.status = STATUS_SUCCEEDED;
            }
        } else {
            session.status = STATUS_FAILED;
        }
        session.touched = Instant.now();
        if (STATUS_SUCCEEDED.equals(session.status)) {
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

    private synchronized void recoverBatch(Session session, List<UploadFile> attempted) {
        try {
            Session current = required(session.id);
            boolean owner = session.uploadToken.equals(current.uploadToken) && current.inflight != null;
            for (UploadFile file : attempted) {
                UploadFile saved = current.files.get(file.index);
                if (owner && file.uploaded) {
                    saved.uploaded = true;
                    saved.storageKey = file.storageKey;
                    saved.sha256 = file.sha256;
                } else if (!saved.uploaded || !file.storageKey.equals(saved.storageKey)) {
                    contents.delete(file.storageKey);
                }
            }
            if (owner) {
                finishBatch(current);
            }
        } catch (RuntimeException failure) {
            LOG.warn("Upload group state and staged input will be reconciled on retry", failure);
        }
    }

    private void expire() {
        for (LineageSharedRecordDO record : repository.sharedRecords(UPLOADS_DIRECTORY, true, 100)) {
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
                if (!List.of(STATUS_PROCESSING, STATUS_SUBMITTING).contains(session.status)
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
            throw new LineageUploadException(EXPIRED_SESSION_MESSAGE, NOT_FOUND);
        }
        LineageSharedRecordDO record = repository.sharedRecord(UPLOADS_DIRECTORY, id);
        if (record == null) {
            throw new LineageUploadException(EXPIRED_SESSION_MESSAGE, NOT_FOUND);
        }
        Session cached = sessions.get(id);
        if (cached == null || cached.persisted.version() != record.version()) {
            cached = restore(record);
            sessions.put(id, cached);
        } else {
            cached.persisted = record;
        }
        if ("expired".equals(cached.status)) {
            throw new LineageUploadException(EXPIRED_SESSION_MESSAGE, NOT_FOUND);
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
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get(FILES_KEY);
        for (int index = 0; index < rows.size(); index++) {
            rows.get(index).put("storage_key", session.files.get(index).storageKey);
        }
        data.put(RESERVED_KEY, session.reserved);
        data.put("upload_token", session.uploadToken);
        data.put("attempt", session.attempt);
        data.put(DRY_RUN_KEY, session.dryRun);
        data.put(CLEANUP_PENDING_KEY, session.cleanupPending);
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
        for (Map<String, Object> row : (List<Map<String, Object>>) data.get(FILES_KEY)) {
            UploadFile file =
                    new UploadFile(
                            ((Number) row.get(INDEX_KEY)).intValue(),
                            String.valueOf(row.get("filename")),
                            ((Number) row.get("size")).longValue(),
                            ((Number) row.get("last_modified")).longValue());
            file.uploaded = Boolean.TRUE.equals(row.get(UPLOADED_KEY));
            file.sha256 = String.valueOf(row.get(SHA256_KEY));
            file.storageKey = String.valueOf(row.get("storage_key"));
            files.add(file);
        }
        Session session =
                new Session(
                        record.id(),
                        data.get(APPLICATION_KEY) == null
                                ? BusinessLine.from(String.valueOf(data.get("line")))
                                : null,
                        data.get(APPLICATION_KEY) == null
                                ? null
                                : new ImportScope(
                                        String.valueOf(data.get(APPLICATION_KEY)),
                                        String.valueOf(data.get("schema")),
                                        ((Number) data.get("catalog_version")).longValue()),
                        files,
                        ((Number) data.get("total_bytes")).longValue(),
                        ((Number) data.get("ignored")).intValue());
        session.status = String.valueOf(data.get(STATUS_KEY));
        session.jobId = data.get(JOB_ID_KEY) == null ? null : String.valueOf(data.get(JOB_ID_KEY));
        session.inflight =
                data.get(INFLIGHT_KEY) == null ? null : ((Number) data.get(INFLIGHT_KEY)).intValue();
        session.received = ((Number) data.get("received")).longValue();
        session.reserved = Boolean.TRUE.equals(data.get(RESERVED_KEY));
        session.uploadToken = String.valueOf(data.get("upload_token"));
        session.attempt = ((Number) data.get("attempt")).intValue();
        session.dryRun = Boolean.TRUE.equals(data.get(DRY_RUN_KEY));
        session.cleanupPending = Boolean.TRUE.equals(data.get(CLEANUP_PENDING_KEY));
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
        if (!STATUS_UPLOADING.equals(current.status)
                || !Integer.valueOf(index).equals(current.inflight)
                || !session.uploadToken.equals(current.uploadToken)) {
            throw new LineageUploadException("上传资格已变化，请刷新后重试。", CONFLICT);
        }
        session.persisted = current.persisted;
    }

    private Map<String, Object> durableSubmit(
            Session session, boolean dryRun, LineageImportJobService jobs) {
        if ((STATUS_SUCCEEDED.equals(session.status) || STATUS_VALIDATED.equals(session.status))
                && dryRun == session.dryRun) {
            return result("id", session.jobId, EXISTING_KEY, true);
        }
        if (List.of(STATUS_PROCESSING, STATUS_SUBMITTING).contains(session.status)) {
            return existingSubmission(session, dryRun, jobs);
        }
        if (!List.of(STATUS_UPLOADING, STATUS_VALIDATED, STATUS_FAILED).contains(session.status)) {
            throw new LineageUploadException("该批次已完成或已取消，请新建上传批次。", CONFLICT);
        }
        if (session.inflight != null || session.files.stream().anyMatch(file -> !file.uploaded)) {
            throw new LineageUploadException("请先上传本批全部文件。", CONFLICT);
        }
        if (STATUS_FAILED.equals(session.status)) {
            session.attempt++;
        }
        session.dryRun = dryRun;
        session.jobId =
                com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(
                                session.id + ":" + dryRun + ":" + session.attempt)
                        .substring(0, 32);
        session.status = STATUS_SUBMITTING;
        save(session);
        ensureSubmitted(session, jobs);
        return result("id", session.jobId, EXISTING_KEY, false);
    }

    private Map<String, Object> existingSubmission(
            Session session,
            boolean dryRun,
            LineageImportJobService jobs) {
        if (session.dryRun != dryRun) {
            throw new LineageUploadException("请等待当前校验或导入完成后再提交下一步。", CONFLICT);
        }
        if (STATUS_SUBMITTING.equals(session.status)) {
            ensureSubmitted(session, jobs);
        }
        return result("id", session.jobId, EXISTING_KEY, true);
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
        } catch (IllegalStateException | LineageDataValidationException failure) {
            LineageSharedRecordDO registered = repository.sharedRecord("jobs", session.jobId);
            if (registered == null) {
                session.status = STATUS_FAILED;
                save(session);
                throw new LineageUploadException(failure.getMessage(), CONFLICT);
            }
            if ("preparing".equals(registered.data().get(STATUS_KEY))) {
                throw new LineageUploadException("任务正在登记，请稍后重试。", CONFLICT);
            }
        }
        session.status = STATUS_PROCESSING;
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
        if (STATUS_SUBMITTING.equals(session.status)) {
            ensureSubmitted(session, durableJobs);
        }
        if (STATUS_PROCESSING.equals(session.status)) {
            LineageJobStatusDTO task;
            try {
                task = durableJobs.get(session.jobId);
            } catch (LineageImportJobNotFoundException expired) {
                if (!session.dryRun && repository.committedRevision(session.jobId) != null) {
                    session.status = STATUS_SUCCEEDED;
                    closeSession(session);
                } else {
                    session.status = STATUS_FAILED;
                    save(session);
                }
                return;
            }
            if (List.of(STATUS_SUCCEEDED, STATUS_FAILED).contains(task.status())) {
                finish(session.id, session.dryRun, task.status());
            }
        }
    }

    private void closeSession(Session session) {
        session.cleanupPending = true;
        Map<String, Object> closed = data(session);
        closed.put(RESERVED_KEY, false);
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
            for (LineageSharedRecordDO record : repository.sharedRecords(UPLOADS_DIRECTORY, false, 100)) {
                if (Boolean.TRUE.equals(record.data().get(CLEANUP_PENDING_KEY))) {
                    closeSession(restore(record));
                }
            }
            for (LineageSharedRecordDO record : repository.expiredSharedRecords(UPLOADS_DIRECTORY, 20)) {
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
                                                INDEX_KEY,
                                                file.index,
                                                "filename",
                                                file.filename,
                                                "size",
                                                file.size,
                                                "last_modified",
                                                file.lastModified,
                                                UPLOADED_KEY,
                                                file.uploaded,
                                                SHA256_KEY,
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
                APPLICATION_KEY,
                session.scope == null ? null : session.scope.application(),
                "schema",
                session.scope == null ? null : session.scope.schema(),
                "catalog_version",
                session.scope == null ? null : session.scope.catalogVersion(),
                STATUS_KEY,
                session.status,
                "total",
                session.files.size(),
                "total_bytes",
                session.totalBytes,
                "ignored",
                session.ignored,
                JOB_ID_KEY,
                session.jobId,
                UPLOADED_KEY,
                uploaded,
                "uploaded_bytes",
                uploadedBytes,
                "received",
                session.received,
                INFLIGHT_KEY,
                session.inflight,
                FILES_KEY,
                fileRows);
    }

    private String inputName(String value) {
        String normalized = value == null ? "" : value.replace('\\', '/');
        boolean invalidRelativePath = normalized.isBlank() || normalized.length() > 400
                || normalized.startsWith("/") || normalized.contains(":");
        if (invalidRelativePath || normalized.endsWith("/") || !normalized.toLowerCase().endsWith(".json")) {
            throw new LineageUploadException("请提供目录内有效的 JSON 相对文件名，不能包含上级路径或盘符。");
        }
        for (String part : normalized.split("/", -1)) {
            if (invalidPathSegment(part)) {
                throw new LineageUploadException("请提供目录内有效的 JSON 相对文件名，不能包含上级路径或盘符。");
            }
        }
        return normalized;
    }

    private boolean invalidPathSegment(String part) {
        return part.isBlank()
                || ".".equals(part)
                || "..".equals(part)
                || part.chars().anyMatch(character -> character < 32);
    }

    private boolean ignoredPath(String value) {
        return java.util.Arrays.stream(value.split("/"))
                .anyMatch(part -> ".ipynb_checkpoints".equalsIgnoreCase(part));
    }

    private void removeFiles(Session session) {
        if (session == null || !session.reserved) {
            return;
        }
        contents.deleteOwner(UPLOADS_DIRECTORY, session.id);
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
        private String status = STATUS_UPLOADING;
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
