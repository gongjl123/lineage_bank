package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.api.lineage.dto.LineageJobStatusDTO;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import com.icbc.val.app.api.impl.lineage.converter.LineageJobResultPersistence;

import com.icbc.val.api.lineage.LineageImportJobNotFoundException;
import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.api.lineage.LineageImportActor;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.exception.WriterBusyException;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 持久化登记和恢复集群任务，本实例通过单个工作线程执行，并限制排队资源。 */
@Service
public class LineageImportJobServiceImpl implements LineageImportJobService {
    private static final String APPLICATION_KEY = "application";
    private static final String DRY_RUN_KEY = "dry_run";
    private static final String ERROR_KEY = "error";
    private static final String FILENAME_KEY = "filename";
    private static final String FINISHED_AT_KEY = "finished_at";
    private static final String JOB_INPUTS_DIRECTORY = "job-inputs";
    private static final String MESSAGE_KEY = "message";
    private static final String PHASE_KEY = "phase";
    private static final String PHASE_PREPARING = "preparing";
    private static final String PHASE_PROCESSED_KEY = "phase_processed";
    private static final String PHASE_RECONCILING = "reconciling";
    private static final String PHASE_TOTAL_KEY = "phase_total";
    private static final String PHASE_WAITING_FOR_WRITER = "waiting_for_writer";
    private static final String PREPARED_RESULT_KEY = "prepared_result";
    private static final String PREVIEW_TOKEN_KEY = "preview_token";
    private static final String PROCESSED_KEY = "processed";
    private static final String RECONCILE_ON_ERROR_KEY = "reconcile_on_error";
    private static final String STATUS_FAILED = "failed";
    private static final String STATUS_KEY = "status";
    private static final String STATUS_QUEUED = "queued";
    private static final String STATUS_SUCCEEDED = "succeeded";
    private static final String TOTAL_KEY = "total";
    private static final String UPDATED_AT_KEY = "updated_at";
    private static final String WORKER_TOKEN_KEY = "worker_token";

    private static final int HISTORY_LIMIT = 20;
    private static final long LEASE_MILLIS = 120000;
    private static final Logger LOG = LoggerFactory.getLogger(LineageImportJobServiceImpl.class);
    private final LineageServiceImpl store;
    private final LineageRepository repository;
    private final SharedFiles files;
    private final LineageImportActor actor;
    private final ExecutorService executor =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "lineage-import");
                        thread.setDaemon(true);
                        return thread;
                    });
    private final Map<String, Map<String, Object>> jobs = new LinkedHashMap<>();
    private final Map<String, String> tokens = new HashMap<>();
    private final Map<String, Consumer<String>> callbacks = new HashMap<>();
    private volatile boolean closed;
    private boolean working;

    public LineageImportJobServiceImpl(LineageServiceImpl store) {
        this(store, () -> LineageImportActor.UNKNOWN);
    }

    @Autowired
    public LineageImportJobServiceImpl(LineageServiceImpl store, LineageImportActor actor) {
        this.actor = actor;
        this.store = store;
        this.repository =
                Objects.requireNonNull(store.repository(), "A durable job repository is required");
        this.files = new SharedFiles(repository);
    }

    @Override
    public synchronized String submit(List<ImportFile> input, boolean dryRun) {
        return submit(input, dryRun, ignored -> {});
    }

    @Override
    public synchronized String submit(
            List<ImportFile> input, boolean dryRun, Consumer<String> onFinish) {
        return submitWithId(UUID.randomUUID().toString().replace("-", ""), input, dryRun, onFinish);
    }

    @Override
    public synchronized String submitWithId(
            String id, List<ImportFile> input, boolean dryRun, Consumer<String> onFinish) {
        if (closed) {
            throw new IllegalStateException("服务正在停止，暂不接受新的导入任务。");
        }
        LineageSharedRecordDO existing = repository.sharedRecord("jobs", id);
        if (existing != null) {
            if (PHASE_PREPARING.equals(existing.data().get(STATUS_KEY))) {
                throw new IllegalStateException("任务正在登记输入，请稍后重试。");
            }
            return id;
        }
        if (repository.committedRevision(id) != null) {
            throw new IllegalStateException("该批次已提交，但任务历史已过期，请刷新数据概览核对。");
        }
        String line = input.isEmpty() ? "" : input.get(0).scopeKey();
        LineageSharedRecordDO preparing = register(id, input.size(), line, dryRun, "import");
        return prepare(preparing, input, onFinish);
    }

    private String prepare(
            LineageSharedRecordDO preparing, List<ImportFile> input, Consumer<String> onFinish) {
        String id = preparing.id();
        callbacks.put(id, onFinish);
        try {
            List<Map<String, Object>> manifest = files.stage(input, id, 512L * 1024 * 1024);
            repository.createSharedRecord(
                    JOB_INPUTS_DIRECTORY,
                    id,
                    result("files", manifest),
                    false,
                    0,
                    new LineageSharedRecordLimitsDO(86400000, 0, 0));
            Map<String, Object> queued = new LinkedHashMap<>(preparing.data());
            queued.put(STATUS_KEY, STATUS_QUEUED);
            repository.updateSharedRecord(preparing, queued, true, 0, 86400000);
            claim(id);
            return id;
        } catch (RuntimeException failure) {
            failPreparation(id, failure);
            throw failure;
        }
    }

    @Override
    public synchronized String submitReassignment(
            List<LineageDocumentSelectionParam> documents, BusinessLine line, String previewToken) {
        store.validateReassignment(documents, line, previewToken);
        return registerReassignment(documents, line.code(), null, previewToken);
    }

    @Override
    public synchronized String submitScopedReassignment(
            List<LineageDocumentSelectionParam> documents, ImportScope scope, String previewToken) {
        store.validateScopedReassignment(documents, scope, previewToken);
        return registerReassignment(documents, scope.key(), scope, previewToken);
    }

    private String registerReassignment(
            List<LineageDocumentSelectionParam> documents,
            String line,
            ImportScope scope,
            String previewToken) {
        String id = UUID.randomUUID().toString().replace("-", "");
        LineageSharedRecordDO preparing = register(id, documents.size(), line, false, "reassign");
        try {
            List<Map<String, Object>> selection =
                    documents.stream()
                            .map(
                                    item ->
                                            result(
                                                    "dataset_id",
                                                    item.datasetId(),
                                                    "hash",
                                                    item.hash()))
                            .toList();
            repository.createSharedRecord(
                    JOB_INPUTS_DIRECTORY,
                    id,
                    result(
                            "documents",
                            selection,
                            "actor",
                            preparing.data().get("actor"),
                            "line",
                            line,
                            APPLICATION_KEY,
                            scope == null ? null : scope.application(),
                            "schema",
                            scope == null ? null : scope.schema(),
                            "catalog_version",
                            scope == null ? null : scope.catalogVersion(),
                            PREVIEW_TOKEN_KEY,
                            previewToken),
                    false,
                    0,
                    new LineageSharedRecordLimitsDO(86400000, 0, 0));
            Map<String, Object> queued = new LinkedHashMap<>(preparing.data());
            queued.put(STATUS_KEY, STATUS_QUEUED);
            repository.updateSharedRecord(preparing, queued, true, 0, 86400000);
            claim(id);
            return id;
        } catch (RuntimeException failure) {
            failPreparation(id, failure);
            throw failure;
        }
    }

    private LineageSharedRecordDO register(
            String id, int total, String line, boolean dryRun, String operation) {
        if (closed) {
            throw new IllegalStateException("服务正在停止，暂不接受新的导入任务。");
        }
        long now = System.currentTimeMillis();
        Map<String, Object> data =
                result(
                        "id",
                        id,
                        STATUS_KEY,
                        PHASE_PREPARING,
                        PHASE_KEY,
                        STATUS_QUEUED,
                        TOTAL_KEY,
                        total,
                        PROCESSED_KEY,
                        0,
                        PHASE_TOTAL_KEY,
                        total,
                        PHASE_PROCESSED_KEY,
                        0,
                        FILENAME_KEY,
                        "",
                        "line",
                        line,
                        DRY_RUN_KEY,
                        dryRun,
                        "operation",
                        operation,
                        "started_at",
                        now,
                        UPDATED_AT_KEY,
                        now,
                        WORKER_TOKEN_KEY,
                        "");
        data.put("actor", actor.current());
        LineageSharedRecordDO record =
                repository.createSharedRecord(
                        "jobs", id, data, true, 0, new LineageSharedRecordLimitsDO(86400000, 1, 0));
        // 暂存输入前，即使清理失败，也不能丢失已经登记成功的任务归属。
        try {
            trimHistory();
        } catch (RuntimeException cleanup) {
            LOG.warn("Job history cleanup will be retried", cleanup);
        }
        return record;
    }

    static String publicFailure(RuntimeException failure) {
        if (failure instanceof LineageStorageException) {
            return LineageErrorCode.STORAGE_UNAVAILABLE.getDesc();
        }
        if (isPublicReadFailure(failure)) {
            return failure.getMessage();
        }
        if (failure instanceof LineageBizException business) {
            return business.getStatus() >= 500
                    ? LineageErrorCode.INTERNAL_ERROR.getDesc()
                    : business.getDesc();
        }
        if ((failure instanceof IllegalArgumentException
                        || failure instanceof IllegalStateException)
                && failure.getMessage() != null
                && !failure.getMessage().isBlank()) {
            return failure.getMessage();
        }
        return LineageErrorCode.INTERNAL_ERROR.getDesc();
    }

    private static boolean isPublicReadFailure(RuntimeException failure) {
        return failure instanceof com.icbc.val.domain.model.lineage.exception.LineageReadLimitException
                || failure
                        instanceof
                        com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException
                || failure
                        instanceof
                        com.icbc.val.domain.model.lineage.exception.LineageReadVersionException
                || failure
                        instanceof
                        com.icbc.val.domain.model.lineage.exception
                                .LineageReadProjectionException;
    }

    private void failPreparation(String id, RuntimeException failure) {
        LOG.error("Job {} input preparation failed", id, failure);
        LineageSharedRecordDO record = repository.sharedRecord("jobs", id);
        if (record != null && PHASE_PREPARING.equals(record.data().get(STATUS_KEY))) {
            Map<String, Object> data = new LinkedHashMap<>(record.data());
            data.putAll(
                    result(
                            STATUS_KEY,
                            STATUS_FAILED,
                            PHASE_KEY,
                            STATUS_FAILED,
                            ERROR_KEY,
                            publicFailure(failure),
                            FINISHED_AT_KEY,
                            System.currentTimeMillis()));
            if (failure instanceof LineageDataValidationException invalid) {
                List<String> filenames = failedFiles(invalid);
                data.put("issues", invalid.getIssues());
                data.put("failed_files", filenames);
                if (!filenames.isEmpty()) {
                    data.put(FILENAME_KEY, filenames.get(0));
                }
            }
            repository.updateSharedRecord(record, data, false, 0, 86400000);
            try {
                files.deleteTask(id);
            } catch (RuntimeException cleanup) {
                LOG.warn("Failed task input cleanup will be retried", cleanup);
            }
        }
    }

    @Override
    public LineageJobStatusDTO get(String id) {
        LineageSharedRecordDO record = repository.sharedRecord("jobs", id);
        if (record == null) {
            throw new LineageImportJobNotFoundException("任务不存在或已过期，请刷新数据概览确认导入状态。");
        }
        Map<String, Object> value = new LinkedHashMap<>(record.data());
        mergeLocalProgress(id, record, value);
        boolean abandoned =
                record.readAt() - record.updatedAt() > LEASE_MILLIS
                        || PHASE_RECONCILING.equals(value.get(STATUS_KEY))
                        || "".equals(value.get(WORKER_TOKEN_KEY));
        if (active(value) && abandoned && !Boolean.TRUE.equals(value.get(DRY_RUN_KEY))) {
            DatabaseRevision committed = repository.committedRevision(id);
            if (committed != null) {
                Map<String, Object> reconciled = completed(record.data(), committed);
                try {
                    repository.updateSharedRecord(record, reconciled, false, 0, 86400000);
                } catch (IllegalStateException race) {
                }
                value = reconciled;
            }
        }
        long finished =
                ((Number) value.getOrDefault(FINISHED_AT_KEY, System.currentTimeMillis()))
                        .longValue();
        value.put(
                "elapsed_millis",
                Math.max(0, finished - ((Number) value.get("started_at")).longValue()));
        value.put(
                "idle_millis",
                Math.max(0, finished - ((Number) value.get(UPDATED_AT_KEY)).longValue()));
        value.remove(WORKER_TOKEN_KEY);
        value.remove(PREPARED_RESULT_KEY);
        return LineageResponseConverter.jobStatus(value);
    }

    private synchronized void mergeLocalProgress(
            String id,
            LineageSharedRecordDO record,
            Map<String, Object> value) {
        if (tokens.get(id) != null
                && tokens.get(id).equals(record.data().get(WORKER_TOKEN_KEY))
                && active(record.data())) {
            Map<String, Object> local = jobs.get(id);
            if (local != null && active(local)) {
                value.putAll(local);
            }
        }
    }

    @Override
    public void recoverPending() {
        try {
            List<String> local;
            synchronized (this) {
                local = new ArrayList<>(tokens.keySet());
            }
            for (String id : local) {
                persist(id);
            }
            synchronized (this) {
                if (closed || working) {
                    return;
                }
            }
            for (LineageSharedRecordDO record : repository.sharedRecords("jobs", true, 10)) {
                if (PHASE_PREPARING.equals(record.data().get(STATUS_KEY))) {
                    if (record.readAt() - record.updatedAt() > LEASE_MILLIS) {
                        failPreparation(record.id(), new IllegalStateException("任务输入登记中断，请重新提交。"));
                    }
                } else {
                    claim(record.id());
                }
            }
            cleanExpiredInputsAndJobs();
        } catch (RuntimeException exception) {
            LOG.warn(
                    "Job coordination is temporarily unavailable; durable state is retained",
                    exception);
        }
    }

    private void cleanExpiredInputsAndJobs() {
        for (LineageSharedRecordDO input : repository.expiredSharedRecords(JOB_INPUTS_DIRECTORY, 20)) {
            LineageSharedRecordDO task = repository.sharedRecord("jobs", input.id());
            if ((task == null || !active(task.data()))
                    && repository.deleteSharedRecord(input)) {
                files.deleteTask(input.id());
            }
        }
        List<LineageSharedRecordDO> expiredJobs = repository.expiredSharedRecords("jobs", 20);
        if (!expiredJobs.isEmpty()) {
            Set<String> referenced = referencedJobs();
            for (LineageSharedRecordDO old : expiredJobs) {
                removeHistory(old, referenced);
            }
        }
    }

    /** 按记录版本认领任务；其他实例的工作租约仍有效时等待，认领成功后才交给本地线程。 */
    private synchronized void claim(String id) {
        if (closed || working) {
            return;
        }
        LineageSharedRecordDO record = repository.sharedRecord("jobs", id);
        if (cannotClaim(record)) {
            return;
        }
        if (Boolean.TRUE.equals(record.data().get(PHASE_WAITING_FOR_WRITER))
                && record.readAt() - record.updatedAt() < 1000) {
            return;
        }
        String currentToken = String.valueOf(record.data().getOrDefault(WORKER_TOKEN_KEY, ""));
        if (!currentToken.isEmpty() && record.readAt() - record.updatedAt() <= LEASE_MILLIS) {
            return;
        }
        String token = UUID.randomUUID().toString();
        Map<String, Object> data = new LinkedHashMap<>(record.data());
        if (PHASE_RECONCILING.equals(data.get(STATUS_KEY))) {
            data.put(RECONCILE_ON_ERROR_KEY, true);
        }
        data.putAll(
                result(
                        WORKER_TOKEN_KEY,
                        token,
                        STATUS_KEY,
                        "running",
                        PHASE_KEY,
                        STATUS_QUEUED,
                        UPDATED_AT_KEY,
                        System.currentTimeMillis()));
        try {
            repository.updateSharedRecord(record, data, true, 0, 86400000);
        } catch (IllegalStateException race) {
            return;
        }
        jobs.put(id, data);
        tokens.put(id, token);
        working = true;
        pruneLocal();
        executor.submit(() -> run(id));
    }

    private boolean cannotClaim(LineageSharedRecordDO record) {
        return record == null
                || !active(record.data())
                || PHASE_PREPARING.equals(record.data().get(STATUS_KEY));
    }

    /** 执行持久化任务；写锁忙则排队，提交结果待核实则进入 reconciling，不直接判失败。 */
    @SuppressWarnings("unchecked")
    private void run(String id) {
        String status = STATUS_FAILED;
        boolean retry = false;
        Map<String, Object> outcome = result(PHASE_KEY, STATUS_FAILED, ERROR_KEY, "任务意外中断，请查看服务日志并核对结果。");
        store.beginOperation(id);
        try {
            Map<String, Object> job;
            synchronized (this) {
                job = new LinkedHashMap<>(jobs.get(id));
            }
            LineageSharedRecordDO input = repository.sharedRecord(JOB_INPUTS_DIRECTORY, id);
            if (input == null) {
                throw new IllegalStateException("任务输入清单不存在，请重新上传。");
            }
            LineageWriteResultDTO report;
            if ("reassign".equals(job.get("operation"))) {
                List<LineageDocumentSelectionParam> selection =
                        ((List<Map<String, Object>>) input.data().get("documents"))
                                .stream()
                                        .map(
                                                row ->
                                                        new LineageDocumentSelectionParam(
                                                                String.valueOf(
                                                                        row.get("dataset_id")),
                                                                String.valueOf(row.get("hash"))))
                                        .toList();
                report =
                        input.data().get(APPLICATION_KEY) == null
                                ? store.reassign(
                                        selection,
                                        BusinessLine.from(String.valueOf(input.data().get("line"))),
                                        String.valueOf(input.data().get(PREVIEW_TOKEN_KEY)),
                                        progress -> reportProgress(id, progress))
                                : store.reassignScoped(
                                        selection,
                                        new ImportScope(
                                                String.valueOf(input.data().get(APPLICATION_KEY)),
                                                String.valueOf(input.data().get("schema")),
                                                ((Number) input.data().get("catalog_version"))
                                                        .longValue()),
                                        String.valueOf(input.data().get(PREVIEW_TOKEN_KEY)),
                                        progress -> reportProgress(id, progress));
            } else {
                List<ImportFile> inputFiles =
                        files.restore((List<Map<String, Object>>) input.data().get("files"));
                report =
                        store.importFiles(
                                inputFiles,
                                Boolean.TRUE.equals(job.get(DRY_RUN_KEY)),
                                progress -> reportProgress(id, progress));
            }
            status = STATUS_SUCCEEDED;
            outcome =
                    result(
                            PHASE_KEY,
                            "complete",
                            PROCESSED_KEY,
                            job.get(TOTAL_KEY),
                            FILENAME_KEY,
                            "",
                            MESSAGE_KEY,
                            "处理完成",
                            PHASE_TOTAL_KEY,
                            job.get(TOTAL_KEY),
                            PHASE_PROCESSED_KEY,
                            job.get(TOTAL_KEY),
                            "result",
                            LineageJobResultPersistence.toMap(report));
        } catch (PublicationAlreadyCommitted committed) {
            status = STATUS_SUCCEEDED;
            outcome = completed(repository.sharedRecord("jobs", id).data(), committed.revision());
        } catch (WriterBusyException busy) {
            status = STATUS_QUEUED;
            retry = true;
            outcome =
                    result(
                            PHASE_KEY,
                            STATUS_QUEUED,
                            MESSAGE_KEY,
                            "等待其他实例完成数据变更",
                            WORKER_TOKEN_KEY,
                            "",
                            PHASE_WAITING_FOR_WRITER,
                            true);
        } catch (CommitUncertainException uncertain) {
            status = PHASE_RECONCILING;
            retry = true;
            outcome =
                    result(
                            PHASE_KEY,
                            "committing",
                            MESSAGE_KEY,
                            uncertain.getMessage(),
                            WORKER_TOKEN_KEY,
                            "",
                            PHASE_WAITING_FOR_WRITER,
                            true,
                            RECONCILE_ON_ERROR_KEY,
                            true);
        } catch (LineageDataValidationException exception) {
            outcome =
                    result(
                            PHASE_KEY,
                            STATUS_FAILED,
                            ERROR_KEY,
                            "数据校验失败，本批未写入。",
                            "issues",
                            exception.getIssues(),
                            "failed_files",
                            failedFiles(exception));
        } catch (LineageStorageException exception) {
            boolean reconciling;
            synchronized (this) {
                reconciling = Boolean.TRUE.equals(jobs.get(id).get(RECONCILE_ON_ERROR_KEY));
            }
            if (closed || reconciling) {
                status = PHASE_RECONCILING;
                retry = true;
                outcome =
                        result(
                                PHASE_KEY,
                                "committing",
                                MESSAGE_KEY,
                                closed ? "服务正在停止，任务将在恢复后核实提交状态" : "等待数据库恢复后核实提交状态",
                                WORKER_TOKEN_KEY,
                                "",
                                PHASE_WAITING_FOR_WRITER,
                                true);
            } else {
                LOG.error("Job {} storage operation failed", id, exception);
                outcome.put(ERROR_KEY, publicFailure(exception));
            }
        } catch (RuntimeException exception) {
            if (closed) {
                status = PHASE_RECONCILING;
                retry = true;
                outcome =
                        result(
                                PHASE_KEY,
                                STATUS_QUEUED,
                                MESSAGE_KEY,
                                "服务正在停止，任务将在恢复后核实并继续处理",
                                WORKER_TOKEN_KEY,
                                "",
                                RECONCILE_ON_ERROR_KEY,
                                true);
            } else {
                LOG.error("Job {} failed", id, exception);
                outcome.put(ERROR_KEY, publicFailure(exception));
            }
        } catch (Error error) {
            LOG.error("Job {} terminated unexpectedly", id, error);
            outcome.put(ERROR_KEY, "任务异常中断（" + error.getClass().getSimpleName() + "），请核对结果。");
            throw error;
        } finally {
            // 收尾仍需借连接保存状态；暂时清除中断标记，避免连接池立即拒绝借出连接。
            finishJob(id, status, retry, outcome);
        }
    }

    private void finishJob(String id, String status, boolean retry, Map<String, Object> outcome) {
        boolean interrupted = Thread.interrupted();
        try {
            store.endOperation();
            try {
                Consumer<String> callback;
                synchronized (this) {
                    callback = callbacks.get(id);
                }
                if (!retry && callback != null && owns(id)) {
                    callback.accept(status);
                }
            } catch (RuntimeException | Error cleanup) {
                LOG.error("Job session cleanup failed; committed result is unchanged", cleanup);
            } finally {
                synchronized (this) {
                    jobs.get(id).putAll(outcome);
                    update(id, STATUS_KEY, status);
                }
                try {
                    persist(id);
                } catch (RuntimeException failure) {
                    LOG.warn(
                            "Final job state will be reconciled from its publication", failure);
                }
                if (!retry) {
                    try {
                        LineageSharedRecordDO durable = repository.sharedRecord("jobs", id);
                        if (durable != null && !active(durable.data())) {
                            files.deleteTask(id);
                        }
                    } catch (RuntimeException cleanup) {
                        LOG.warn("Task input cleanup will be retried", cleanup);
                    }
                }
                synchronized (this) {
                    tokens.remove(id);
                    if (!retry) {
                        callbacks.remove(id);
                    }
                    working = false;
                    pruneLocal();
                }
                if (!closed) {
                    recoverPending();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean owns(String id) {
        LineageSharedRecordDO record = repository.sharedRecord("jobs", id);
        synchronized (this) {
            return record != null
                    && Objects.equals(tokens.get(id), record.data().get(WORKER_TOKEN_KEY));
        }
    }

    private void persist(String id) {
        Map<String, Object> local;
        String token;
        synchronized (this) {
            token = tokens.get(id);
            if (token == null) {
                return;
            }
            local = new LinkedHashMap<>(jobs.get(id));
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            LineageSharedRecordDO record = repository.sharedRecord("jobs", id);
            if (record == null || !token.equals(record.data().get(WORKER_TOKEN_KEY))) {
                return;
            }
            if (!active(record.data())) {
                return;
            }
            Map<String, Object> data = new LinkedHashMap<>(record.data());
            local.remove(PREPARED_RESULT_KEY);
            data.putAll(local);
            try {
                repository.updateSharedRecord(record, data, active(data), 0, 86400000);
                return;
            } catch (IllegalStateException race) {
                if (attempt == 2) {
                    throw race;
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> completed(Map<String, Object> job, DatabaseRevision revision) {
        Map<String, Object> data = new LinkedHashMap<>(job);
        Map<String, Object> report =
                new LinkedHashMap<>(
                        (Map<String, Object>) job.getOrDefault(PREPARED_RESULT_KEY, Map.of()));
        report.put("revision", revision);
        report.put("recovered", true);
        data.putAll(
                result(
                        STATUS_KEY,
                        STATUS_SUCCEEDED,
                        PHASE_KEY,
                        "complete",
                        PROCESSED_KEY,
                        job.get(TOTAL_KEY),
                        PHASE_PROCESSED_KEY,
                        job.get(TOTAL_KEY),
                        MESSAGE_KEY,
                        "已核实数据提交完成",
                        "result",
                        report,
                        UPDATED_AT_KEY,
                        System.currentTimeMillis(),
                        FINISHED_AT_KEY,
                        System.currentTimeMillis()));
        return data;
    }

    private List<String> failedFiles(LineageDataValidationException exception) {
        List<String> result = new ArrayList<>();
        exception
                .getIssues()
                .forEach(
                        issue -> {
                            if (!issue.document().isBlank() && !result.contains(issue.document())) {
                                result.add(issue.document());
                            }
                        });
        return result;
    }

    private synchronized void update(String id, Object... values) {
        Map<String, Object> job = jobs.get(id);
        for (int index = 0; index < values.length; index += 2) {
            job.put(String.valueOf(values[index]), values[index + 1]);
        }
        job.put(UPDATED_AT_KEY, System.currentTimeMillis());
        if (!active(job)) {
            job.put(FINISHED_AT_KEY, System.currentTimeMillis());
        }
    }

    private synchronized void reportProgress(String id, ImportProgress progress) {
        update(
                id,
                PHASE_KEY,
                progress.phase(),
                PHASE_PROCESSED_KEY,
                progress.completed(),
                PHASE_TOTAL_KEY,
                progress.total(),
                FILENAME_KEY,
                progress.filename(),
                MESSAGE_KEY,
                progress.message());
        if ("validating".equals(Objects.requireNonNull(progress.phase()))) {
            jobs.get(id).put(PROCESSED_KEY, progress.completed());
        }
    }

    private boolean active(Map<String, Object> job) {
        return List.of(PHASE_PREPARING, STATUS_QUEUED, "running", PHASE_RECONCILING)
                .contains(String.valueOf(job.get(STATUS_KEY)));
    }

    private void trimHistory() {
        List<LineageSharedRecordDO> history = repository.sharedRecords("jobs", false, 100);
        Set<String> referenced = referencedJobs();
        for (int index = HISTORY_LIMIT; index < history.size(); index++) {
            removeHistory(history.get(index), referenced);
        }
    }

    private Set<String> referencedJobs() {
        Set<String> referenced = new HashSet<>();
        for (LineageSharedRecordDO upload : repository.sharedRecords("uploads", true, 10)) {
            if (upload.data().get("job_id") != null) {
                referenced.add(String.valueOf(upload.data().get("job_id")));
            }
        }
        return referenced;
    }

    private synchronized void removeHistory(LineageSharedRecordDO old, Set<String> referenced) {
        if (!active(old.data())
                && !referenced.contains(old.id())
                && repository.deleteSharedRecord(old)) {
            LineageSharedRecordDO input = repository.sharedRecord(JOB_INPUTS_DIRECTORY, old.id());
            if (input != null) {
                repository.deleteSharedRecord(input);
            }
            files.deleteTask(old.id());
            jobs.remove(old.id());
            callbacks.remove(old.id());
        }
    }

    private void pruneLocal() {
        while (jobs.size() > HISTORY_LIMIT) {
            String oldest = jobs.keySet().iterator().next();
            if (tokens.containsKey(oldest)) {
                return;
            }
            jobs.remove(oldest);
            callbacks.remove(oldest);
        }
    }

    @Override
    public void close() {
        close(30000, 10000);
    }

    /** 等待必须放在同步块外，工作线程还需要本对象的锁更新状态和完成收尾。 */
    void close(long gracefulMillis, long interruptedMillis) {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            executor.shutdown();
        }
        boolean interrupted = false;
        try {
            if (executor.awaitTermination(gracefulMillis, TimeUnit.MILLISECONDS)) {
                return;
            }
        } catch (InterruptedException exception) {
            interrupted = true;
        }
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(interruptedMillis, TimeUnit.MILLISECONDS)) {
                LOG.warn(
                        "Import worker has not stopped within the shutdown deadline; durable task state is retained for recovery");
            }
        } catch (InterruptedException exception) {
            interrupted = true;
            LOG.warn(
                    "Interrupted while waiting for import worker shutdown; durable task state is retained for recovery");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }
}
