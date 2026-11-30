package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.dto.LineageCatalogDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageCatalogPublicationDTO;
import com.icbc.val.api.lineage.dto.LineageClusterStatusDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentDetailDTO;
import com.icbc.val.api.lineage.dto.LineageDocumentsDTO;
import com.icbc.val.api.lineage.dto.LineageMetadataDTO;
import com.icbc.val.api.lineage.dto.LineageMetadataPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageReassignmentItemDTO;
import com.icbc.val.api.lineage.dto.LineageReassignmentPreviewDTO;
import com.icbc.val.api.lineage.dto.LineageWriteResultDTO;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.app.api.impl.lineage.converter.LineagePages;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.ImportBatch;
import com.icbc.val.domain.model.lineage.ImportDecision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO;
import com.icbc.val.domain.model.lineage.LineageQueryMode;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.LineageSource;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.NormalizedDocument;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.QualifiedReference;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import com.icbc.val.domain.model.lineage.graph.ValueLineageDecider;
import com.icbc.val.domain.model.lineage.query.LineageDocumentMatchDO;
import com.icbc.val.domain.model.lineage.query.LineageDocumentQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.icbc.val.api.lineage.param.*;

/** 协调文档事务、目录发布和不可变在线快照；数据库提交成功后再切换对外查询状态。 */
@Service
public class LineageServiceImpl implements LineageService {
    private static final String APPLICATION_KEY = "application";
    private static final String CHANGED_KEY = "changed";
    private static final String CONTENT_KEY = "content";
    private static final String DATASET_ID_KEY = "dataset_id";
    private static final String IDENTITY_VERSION_KEY = "identity_version";
    private static final String IMPORT_SCHEMA_KEY = "import_schema";
    private static final String INDEPENDENT_ID_MARKER = ":independent:";
    private static final String ISSUES_KEY = "issues";
    private static final String ISSUES_RETURNED_KEY = "issues_returned";
    private static final String ITEMS_KEY = "items";
    private static final String MAPPINGS_KEY = "mappings";
    private static final String PHASE_VALIDATING = "validating";
    private static final String PREVIEW_KEY = "preview";
    private static final String PREVIEW_TOKEN_KEY = "preview_token";
    private static final String READY_KEY = "ready";
    private static final String REVISION_KEY = "revision";
    private static final long DEFAULT_READINESS_MAX_AGE_MILLIS = 90_000L;
    private static final String STALE_KEY = "stale";
    private static final String STATS_KEY = "stats";
    private static final String TARGET_LINE_KEY = "target_line";
    private static final String TOTAL_KEY = "total";
    private static final String UNCHANGED_KEY = "unchanged";
    private static final String VERSION_KEY = "version";


    private static final Logger LOG = LoggerFactory.getLogger(LineageServiceImpl.class);
    private final LineageRepository repository;
    private final LineageDocumentConverter adapter;
    private final ValueLineageDecider valueLineageDecider;
    private final ImportConflictResolver importConflictResolver = new ImportConflictResolver();
    // 通过一次引用替换发布在线状态；查询线程不会观察到构建到一半的图。
    private volatile LineageSnapshot snapshot;
    private final boolean onDemand;
    private final LineagePublicationLimitsDO publicationLimits;
    // 写入准备状态与在线查询快照分开；按需模式的完整图只在本次发布期间存在。
    private final ThreadLocal<LineageSnapshot> publicationState = new ThreadLocal<>();
    private final ThreadLocal<LineagePublicationBudget> publicationBudget = new ThreadLocal<>();
    // 一个 HTTP 读取请求固定一个版本，后台刷新后也继续使用原快照完成当前请求。
    private final ThreadLocal<LineageSnapshot> requestSnapshot = new ThreadLocal<>();
    private final ThreadLocal<String> operationId = new ThreadLocal<>();
    private final LongSupplier monotonicClock;
    private volatile RefreshCheck refreshCheck;
    private long readinessMaxAgeMillis = DEFAULT_READINESS_MAX_AGE_MILLIS;

    @Value("${lineage.query.mapped-read-enabled:false}")
    private boolean mappedReadEnabled;

    @Value("${lineage.query.detail-read-enabled:false}")
    private boolean detailReadEnabled;

    @Value("${lineage.query.business-read-enabled:false}")
    private boolean businessReadEnabled;

    @Value("${lineage.cluster.write-lease-millis:120000}")
    private long writeLeaseMillis = 120000;

    private WriteSession activeWrite;

    @Autowired(required = false)
    private DqcMetadataRepository dqcRepository;

    @Autowired(required = false)
    private LineageReadRepository readRepository;

    @Override
    public LineageMetadataDTO metadata() {
        LineageSnapshot current = catalogState();
        return metadataResult(
                current.catalog().metadata(), current.catalogVersion(), current.catalog().mapper());
    }

    @Override
    public List<String> applications() {
        return dqcRepository == null
                ? List.copyOf(catalogState().catalog().metadata().applications().keySet())
                : dqcRepository.applications();
    }

    synchronized LineageMetadataPreviewDTO previewMetadata() {
        if (dqcRepository == null) {
            throw new IllegalArgumentException("DQC 数据源未启用，请配置 lineage.catalog.dqc-enabled");
        }
        LineageSnapshot current = catalogState();
        var next = current.catalog().withMetadata(dqcRepository.load());
        var preview = catalogPreview(current, next, "dqc-refresh");
        return new LineageMetadataPreviewDTO(
                text(preview.get(PREVIEW_TOKEN_KEY)),
                Boolean.TRUE.equals(preview.get(CHANGED_KEY)),
                metadataResult(
                        current.catalog().metadata(),
                        current.catalogVersion(),
                        current.catalog().mapper()),
                metadataResult(next.metadata(), current.catalogVersion() + 1, next.mapper()),
                current.catalog().metadata().differences(next.metadata()));
    }

    synchronized LineageCatalogPublicationDTO publishMetadata(String previewToken) {
        if (dqcRepository == null) {
            throw new IllegalArgumentException("DQC 数据源未启用");
        }
        var loaded = dqcRepository.load();
        return mutate(
                () ->
                        LineageResponseConverter.catalogPublication(
                                publishCatalog(
                                        state().catalog().withMetadata(loaded),
                                        "dqc-refresh",
                                        previewToken,
                                        "Refresh read-only DQC metadata")));
    }

    private LineageMetadataDTO metadataResult(
            DqcMetadataCatalog value, long version, TableNameMapper mappings) {
        return new LineageMetadataDTO(
                value.enabled() || dqcRepository != null,
                version,
                value.fingerprint(),
                value.applications(),
                value.issues(),
                ((List<?>) value.content().get("tables")).size(),
                ((List<?>) value.content().get("columns")).size(),
                mappings.mappings().keySet().stream().filter(ref -> !ref.startsWith("@")).count(),
                detailReads()
                        ? documentReads()
                                .read(
                                        snapshot().revision(),
                                        session -> session.legacyDocumentCount())
                        : snapshot().documents().values().stream()
                                .filter(
                                        item ->
                                                !item.normalized()
                                                        .metadata()
                                                        .containsKey(APPLICATION_KEY))
                                .count());
    }

    public LineageServiceImpl(
            LineageRepository repository,
            LineageDocumentConverter adapter,
            ValueLineageDecider valueLineageDecider,
            TableNameMapper fallbackMapper,
            NameDictionary fallbackDictionary) {
        this(
                repository,
                adapter,
                valueLineageDecider,
                fallbackMapper,
                fallbackDictionary,
                System::nanoTime);
    }

    @Autowired
    public LineageServiceImpl(
            LineageRepository repository,
            LineageDocumentConverter adapter,
            ValueLineageDecider decider,
            TableNameMapper mapper,
            NameDictionary dictionary,
            @Value("${lineage.query.mode:on-demand}") String mode,
            LineageReadRepository reads,
            LineagePublicationLimitsDO limits) {
        this(
                repository,
                adapter,
                decider,
                mapper,
                dictionary,
                System::nanoTime,
                new LineageRuntimeSettings(LineageQueryMode.parse(mode), reads, limits));
    }

    LineageServiceImpl(
            LineageRepository repository,
            LineageDocumentConverter adapter,
            ValueLineageDecider valueLineageDecider,
            TableNameMapper fallbackMapper,
            NameDictionary fallbackDictionary,
            LongSupplier monotonicClock) {
        this(
                repository,
                adapter,
                valueLineageDecider,
                fallbackMapper,
                fallbackDictionary,
                monotonicClock,
                new LineageRuntimeSettings(
                        LineageQueryMode.SNAPSHOT, null, LineagePublicationLimitsDO.defaults()));
    }

    LineageServiceImpl(
            LineageRepository repository,
            LineageDocumentConverter adapter,
            ValueLineageDecider valueLineageDecider,
            TableNameMapper fallbackMapper,
            NameDictionary fallbackDictionary,
            LongSupplier monotonicClock,
            LineageRuntimeSettings runtime) {
        long started = System.nanoTime();
        this.onDemand = runtime.mode() == LineageQueryMode.ON_DEMAND;
        this.publicationLimits = java.util.Objects.requireNonNull(runtime.limits());
        this.readRepository = runtime.reads();
        this.monotonicClock = monotonicClock;
        this.repository = repository;
        if (onDemand && readRepository instanceof com.icbc.val.domain.model.lineage.repository.LineageMappedProjectionSupport support) {
            support.onMappingChange(expected -> rebuildDerivedMappings(support, expected));
        }
        this.adapter = adapter;
        this.valueLineageDecider = valueLineageDecider;
        if (!onDemand) {
            CatalogBundle catalog =
                    new CatalogBundle(
                            repository.loadTableNameMapper(() -> fallbackMapper),
                            repository.loadNameDictionary(() -> fallbackDictionary));
            repository.initializeCatalog(catalog);
        }
        LoadedState state = repository.loadState(!onDemand);
        checked(state.revision(), "");
        List<LineageStoredDocumentDO> loaded = state.documents();
        logMemory("documents-loaded", started, loaded.size());
        Map<String, LineageStoredDocumentDO> restored = new LinkedHashMap<>();
        for (LineageStoredDocumentDO item : loaded) {
            restored.put(item.id(), item);
        }
        install(
                onDemand
                        ? new LineageSnapshot(
                                null,
                                null,
                                Map.of(),
                                state.catalog(),
                                state.revision().catalogVersion(),
                                state.revision())
                        : build(
                                restored,
                                ignored -> {},
                                state.catalog(),
                                state.revision().catalogVersion(),
                                state.revision()));
        if (onDemand) {
            graphStats(snapshot, false);
        }
    }

    @Autowired
    void configureReadinessLimits(
            @Value("${lineage.cluster.readiness-max-age-millis:" + DEFAULT_READINESS_MAX_AGE_MILLIS + "}")
                    long maxAgeMillis) {
        if (maxAgeMillis < 1000 || maxAgeMillis > 3600000) {
            throw new IllegalArgumentException(
                    "Readiness max age must be between 1000 and 3600000 milliseconds");
        }
        readinessMaxAgeMillis = maxAgeMillis;
    }

    private record RefreshCheck(
            DatabaseRevision observed, long checkedAt, long checkedNanos, String error) {}

    /** 写流程优先使用本次发布的工作状态，普通读取使用在线快照。 */
    private LineageSnapshot state() {
        var working = publicationState.get();
        return working == null ? snapshot : working;
    }

    private boolean detailReads() {
        return onDemand || detailReadEnabled;
    }

    /** 按需模式保留名称元数据和版本，释放本次任务的映射、完整文档和图。 */
    private void install(LineageSnapshot value) {
        if (!onDemand) {
            snapshot = value;
            return;
        }
        var summary = value.catalog().mapper().summary();
        var settings =
                new TableNameMapper(
                        Map.of(),
                        Map.of(),
                        text(summary.get("workbook")),
                        text(summary.get("fingerprint")),
                        "database",
                        (String) summary.get("initialized_at"));
        snapshot =
                new LineageSnapshot(
                        null,
                        null,
                        Map.of(),
                        new CatalogBundle(
                                settings, value.catalog().dictionary(), value.catalog().metadata()),
                        value.catalogVersion(),
                        value.revision());
    }

    /** 目录查看、预览按本次请求读取映射；发布任务复用已加载的工作目录。 */
    private synchronized void rebuildDerivedMappings(com.icbc.val.domain.model.lineage.repository.LineageMappedProjectionSupport support,
            DatabaseRevision expected) {
        if (support.mappingsChanged(expected)) {
            mutate(() -> {
                var current = state();
                if (!expected.equals(current.revision())) {
                    throw new com.icbc.val.domain.model.lineage.exception.LineageReadVersionException();
                }
                var next = build(current.documents(), ignored -> {}, current.catalog(), current.catalogVersion(), expected);
                return repository.publishQueryProjection(next.mapped(), activeWrite.prepareCommit(), expected);
            });
        }
    }

    private LineageSnapshot catalogState() {
        LineageSnapshot working = publicationState.get();
        if (working != null) {
            return working;
        }
        LineageSnapshot current = snapshot();
        if (!onDemand) {
            return current;
        }
        var mappings =
                repository.loadTableNameMapper(current.revision(), current.catalog().mapper());
        var catalog =
                new CatalogBundle(
                        mappings, current.catalog().dictionary(), current.catalog().metadata());
        return new LineageSnapshot(
                null, null, Map.of(), catalog, current.catalogVersion(), current.revision());
    }

    private void checkpoint() {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException("任务执行已中断，等待恢复后核实处理结果");
        }
        var budget = publicationBudget.get();
        if (budget != null) {
            budget.checkpoint();
        }
    }

    private Consumer<ImportProgress> guarded(Consumer<ImportProgress> progress) {
        return event -> {
            checkpoint();
            progress.accept(event);
        };
    }

    private void checked(DatabaseRevision revision, String error) {
        refreshCheck =
                new RefreshCheck(
                        revision, System.currentTimeMillis(), monotonicClock.getAsLong(), error);
    }

    @Override
    public LineageSnapshot snapshot() {
        LineageSnapshot pinned = requestSnapshot.get();
        return pinned == null ? snapshot : pinned;
    }

    @Override
    public LineageSnapshot pinSnapshot() {
        LineageSnapshot current = snapshot;
        requestSnapshot.set(current);
        return current;
    }

    @Override
    public void unpinSnapshot() {
        requestSnapshot.remove();
    }

    @Override
    public void scheduledRefresh() {
        try {
            refreshIfChanged();
        } catch (RuntimeException exception) {
            LOG.warn(
                    "Snapshot refresh failed; the last committed snapshot remains available",
                    exception);
        }
    }

    @Override
    public synchronized boolean refreshIfChanged() {
        try {
            return refreshSnapshot();
        } catch (RuntimeException exception) {
            RefreshCheck previous = refreshCheck;
            refreshCheck =
                    new RefreshCheck(
                            previous.observed(),
                            previous.checkedAt(),
                            previous.checkedNanos(),
                            "当前实例刷新失败，请查看服务日志。");
            throw exception;
        }
    }

    /** 按版本差异选择加载文档、重建映射或仅更新元数据，避免无变化时重复构建全图。 */
    private boolean refreshSnapshot() {
        DatabaseRevision latest = repository.revision();
        checked(latest, refreshCheck.error());
        if (latest.equals(state().revision())) {
            checked(latest, "");
            return false;
        }
        if (onDemand) {
            LoadedState state = repository.loadState(false);
            install(
                    new LineageSnapshot(
                            null,
                            null,
                            Map.of(),
                            state.catalog(),
                            state.revision().catalogVersion(),
                            state.revision()));
            checked(repository.revision(), "");
            return true;
        }
        LineageSnapshot current = state();
        boolean documentsChanged =
                !latest.epoch().equals(current.revision().epoch())
                        || latest.documentRevision() != current.revision().documentRevision();
        LoadedState state =
                repository.loadState(documentsChanged, current.revision(), current.documents());
        if (!documentsChanged
                && (!state.revision().epoch().equals(current.revision().epoch())
                        || state.revision().documentRevision()
                                != current.revision().documentRevision())) {
            documentsChanged = true;
            state = repository.loadState(true, current.revision(), current.documents());
        }
        if (documentsChanged) {
            Map<String, LineageStoredDocumentDO> restored = new LinkedHashMap<>();
            for (LineageStoredDocumentDO item : state.documents()) {
                restored.put(item.id(), item);
            }
            snapshot =
                    build(
                            restored,
                            ignored -> {},
                            state.catalog(),
                            state.revision().catalogVersion(),
                            state.revision());
        } else {
            boolean mappingsChanged =
                    !current.catalog()
                            .content()
                            .get(MAPPINGS_KEY)
                            .equals(state.catalog().content().get(MAPPINGS_KEY));
            MappedLineageGraph mapped =
                    mappingsChanged
                            ? new MappedLineageGraph(
                                    current.raw(),
                                    state.catalog().mapper(),
                                    state.catalog().dictionary(),
                                    state.catalog().metadata())
                            : current.mapped()
                                    .withMetadata(
                                            state.catalog().dictionary(),
                                            state.catalog().metadata());
            snapshot =
                    new LineageSnapshot(
                            current.raw(),
                            mapped,
                            current.documents(),
                            state.catalog(),
                            state.revision().catalogVersion(),
                            state.revision());
        }
        checked(repository.revision(), "");
        return true;
    }

    LineageClusterStatusDTO clusterStatus() {
        DatabaseRevision loaded = snapshot().revision();
        RefreshCheck check = refreshCheck;
        long elapsed = monotonicClock.getAsLong() - check.checkedNanos();
        boolean expired =
                elapsed < 0 || elapsed >= TimeUnit.MILLISECONDS.toNanos(readinessMaxAgeMillis);
        boolean stale = !loaded.equals(check.observed());
        String reason;
        if (!check.error().isEmpty()) {
            reason = "refresh_failed";
        } else {
            if (stale) {
                reason = "version_mismatch";
            } else {
                if (expired) {
                    reason = "check_expired";
                } else {
                    reason = READY_KEY;
                }
            }
        }
        return LineageResponseConverter.clusterStatus(
                result(
                        "loaded",
                        loaded,
                        "observed",
                        check.observed(),
                        STALE_KEY,
                        stale,
                        "last_checked_at",
                        check.checkedAt(),
                        "refresh_error",
                        check.error(),
                        "check_age_millis",
                        Math.max(0, TimeUnit.NANOSECONDS.toMillis(elapsed)),
                        "max_check_age_millis",
                        readinessMaxAgeMillis,
                        "check_expired",
                        expired,
                        READY_KEY,
                        READY_KEY.equals(reason),
                        "readiness_reason",
                        reason));
    }

    /**
     * 在可续期的全局写租约内准备变更，先刷新版本并检查同一操作是否已经提交。
     * 按需模式的工作文档及计算预算均绑定本线程，退出时清除引用。
     */
    private <T> T mutate(Supplier<T> change) {
        String operation =
                operationId.get() == null ? UUID.randomUUID().toString() : operationId.get();
        try (WriteSession writer = new WriteSession(repository, operation, writeLeaseMillis)) {
            activeWrite = writer;
            refreshIfChanged();
            DatabaseRevision committed = repository.committedRevision(operation);
            if (committed != null) {
                throw new PublicationAlreadyCommitted(committed);
            }
            if (onDemand) {
                var budget = new LineagePublicationBudget(publicationLimits, monotonicClock);
                publicationBudget.set(budget);
                Map<String, LineageStoredDocumentDO> documents = new java.util.LinkedHashMap<>();
                var input = repository.loadForPublication(state().revision(), publicationLimits);
                budget.loaded(input);
                for (var row : input.state().documents()) {
                    documents.put(row.id(), row);
                }
                publicationState.set(
                        new LineageSnapshot(
                                null,
                                null,
                                documents,
                                input.state().catalog(),
                                input.state().revision().catalogVersion(),
                                input.state().revision()));
            }
            return change.get();
        } finally {
            publicationState.remove();
            publicationBudget.remove();
            activeWrite = null;
        }
    }

    LineageRepository repository() {
        return repository;
    }

    void beginOperation(String id) {
        operationId.set(id);
    }

    void endOperation() {
        operationId.remove();
    }

    /** 处理提交结果不确定的情况：只能核实同一操作，不能直接重放发布事务。 */
    private DatabaseRevision publish(Supplier<DatabaseRevision> change) {
        String operationId = activeWrite.operationId();
        try {
            return change.get();
        } catch (LineageStorageException exception) {
            // COMMIT 的响应丢失不代表提交失败；先按操作标识查询结果，避免重复执行写入。
            DatabaseRevision committed;
            try {
                committed = repository.committedRevision(operationId);
            } catch (RuntimeException reconciliation) {
                exception.addSuppressed(reconciliation);
                throw new CommitUncertainException(operationId, exception);
            }
            if (committed == null) {
                throw exception;
            }
            return committed;
        }
    }

    /** 计算文档差集后提交文档、图和版本，返回带已提交版本的候选快照。 */
    private LineageSnapshot commit(
            LineageSnapshot candidate,
            ImportBatch batch,
            Consumer<ImportProgress> progress,
            int added,
            int updated) {
        return commit(candidate, batch, progress, added, updated, false);
    }

    private LineageSnapshot commit(
            LineageSnapshot candidate, ImportBatch batch, Consumer<ImportProgress> progress,
            int added, int updated, boolean applicationReassignment) {
        checkpoint();

        prepareTaskResult(candidate, batch, added, updated, true);
        WriteLease lease = activeWrite.prepareCommit();
        List<LineageStoredDocumentDO> changed =
                candidate.documents().values().stream()
                        .filter(item -> !item.equals(state().documents().get(item.id())))
                        .toList()
                        .stream()
                        .sorted(Comparator.comparing(LineageStoredDocumentDO::id))
                        .toList();
        List<String> removed =
                state().documents().keySet().stream()
                        .filter(id -> !candidate.documents().containsKey(id))
                        .sorted()
                        .toList();
        DatabaseRevision revision =
                publish(
                        () -> {
                            if (onDemand || (applicationReassignment && (mappedReadEnabled || detailReadEnabled || businessReadEnabled))) {
                                return repository.applyChanges(
                                        new LineageDocumentChangesDO(changed, removed, applicationReassignment),
                                        candidate.raw(),
                                        guarded(progress),
                                        lease,
                                        state().revision(),
                                        candidate.mapped(),
                                        this::checkpoint);
                            } else {
                                if ((mappedReadEnabled
                                        || detailReadEnabled
                                        || businessReadEnabled)) {
                                    return repository.applyChanges(
                                            changed,
                                            removed,
                                            candidate.raw(),
                                            progress,
                                            lease,
                                            state().revision(),
                                            candidate.mapped());
                                } else {
                                    return repository.applyChanges(
                                            changed,
                                            removed,
                                            candidate.raw(),
                                            progress,
                                            lease,
                                            state().revision());
                                }
                            }
                        });
        LineageSnapshot committed = candidate.withRevision(revision);
        return committed;
    }

    /** 提前保存可恢复报告；若业务提交后实例中断，接管任务可结合发布记录还原结果。 */
    private void prepareTaskResult(
            LineageSnapshot candidate, ImportBatch batch, int added, int updated, boolean rebuilt) {
        for (int attempt = 0; attempt < 3; attempt++) {
            var task = repository.sharedRecord("jobs", activeWrite.operationId());
            if (task == null) {
                break;
            }
            Map<String, Object> prepared = new LinkedHashMap<>(task.data());
            Map<String, Object> preparedReport = report(candidate, batch, false);
            preparedReport.putAll(
                    result(
                            "added",
                            added,
                            "updated",
                            updated,
                            "graph_rebuilt",
                            rebuilt,
                            "validation_scope",
                            "merged_graph",
                            "stats_scope",
                            "current_committed_graph",
                            ISSUES_RETURNED_KEY,
                            ((Number) graphStats(candidate, true).get(ISSUES_KEY)).longValue()));
            if ("reassign".equals(task.data().get("operation"))) {
                preparedReport.put(TARGET_LINE_KEY, task.data().get("line"));
            }
            prepared.put("prepared_result", preparedReport);
            try {
                repository.updateSharedRecord(task, prepared, true, 0, 86400000);
                break;
            } catch (IllegalStateException race) {
                if (attempt == 2) {
                    throw race;
                }
            }
        }
    }

    @Override
    public synchronized LineageWriteResultDTO importFiles(List<ImportFile> files, boolean dryRun) {
        return LineageResponseConverter.writeResult(importFiles(files, dryRun, ignored -> {}));
    }

    @Override
    public synchronized LineageWriteResultDTO importFiles(
            List<ImportFile> files, boolean dryRun, Consumer<ImportProgress> progress) {
        if (dryRun && detailReads()) {
            publicationBudget.set(new LineagePublicationBudget(publicationLimits, monotonicClock));
            try {
                return documentReads()
                        .readForPreparation(
                                state().revision(),
                                publicationLimits,
                                read ->
                                        LineageResponseConverter.writeResult(
                                                importFilesInternal(files, true, progress, read)));
            } finally {
                publicationBudget.remove();
            }
        }
        return dryRun
                ? LineageResponseConverter.writeResult(
                        importFilesInternal(files, true, progress, null))
                : mutate(
                        () ->
                                LineageResponseConverter.writeResult(
                                        importFilesInternal(files, false, progress, null)));
    }

    private Map<String, Object> importFilesInternal(
            List<ImportFile> files,
            boolean dryRun,
            Consumer<ImportProgress> progress,
            LineageReadRepository.ReadSession read) {
        return new ImportPreparation(files, dryRun, progress, read).execute();
    }

    private final class ImportPreparation {
        private final long started = System.nanoTime();
        private final List<ImportFile> files;
        private final boolean dryRun;
        private final Consumer<ImportProgress> progress;
        private final LineageReadRepository.ReadSession read;
        private final Map<String, LineageStoredDocumentDO> proposed;
        private final Set<String> persisted;
        private final Map<List<String>, Set<String>> aliases;
        private final ImportConflictResolver.Index names;
        private final Set<String> batchIds = new java.util.HashSet<>();
        private final List<String> skippedEmptyFiles = new ArrayList<>();
        private final List<LineageIssue> validationIssues = new ArrayList<>();
        private final List<Map<String, Object>> importConflicts = new ArrayList<>();
        private final Map<ImportScope, ImportScope> validatedScopes = new LinkedHashMap<>();
        private int changed;
        private int added;
        private int updated;
        private int unchanged;
        private int processed;
        private long conflictBytes;

        private ImportPreparation(List<ImportFile> files, boolean dryRun,
                Consumer<ImportProgress> progress, LineageReadRepository.ReadSession read) {
            this.files = files;
            this.dryRun = dryRun;
            this.progress = progress;
            this.read = read;
            if (read == null) {
                proposed = workingDocuments();
            } else {
                var budget = publicationBudget.get();
                proposed = budget == null ? new LinkedHashMap<>() : budget.workingCopy(Map.of());
            }
            persisted = read == null ? state().documents().keySet() : new LinkedHashSet<>();
            aliases = legacyAliases(proposed);
            names = new ImportConflictResolver.Index(proposed);
        }

        private Map<String, Object> execute() {
            for (ImportFile file : files) {
                prepare(file);
            }
            return finish();
        }

        private void notifyProgress(ImportFile file, String message) {
            progress.accept(new ImportProgress(PHASE_VALIDATING, processed, files.size(), file.filename(), message));
        }

        private void completeFile(ImportFile file, String message) {
            processed++;
            notifyProgress(file, message);
        }

        private String readContent(ImportFile file) {
            try {
                return file.readContent();
            } catch (IOException exception) {
                throw new LineageDataValidationException(
                        List.of(
                                LineageIssue.of(
                                        "STAGED_FILE_READ",
                                        "暂存文件无法读取或校验不一致，请重新上传。",
                                        file.filename(),
                                        "",
                                        LineageIssue.Severity.ERROR)));
            }
        }

        private void prepare(ImportFile file) {
            checkpoint();
            notifyProgress(file, "正在读取文件");
            String content = readContent(file);
            notifyProgress(file, "正在解析和校验文件");
            var budget = publicationBudget.get();
            if (budget != null) {
                budget.input(content);
            }
            if (emptyImportContent(content)) {
                skippedEmptyFiles.add(file.filename());
                completeFile(file, "已跳过空文件");
                return;
            }
            NormalizedDocument normalized = adapter.parseAndNormalize(content, file.filename(), file.line());
            collectIssues(normalized);
            file = validateScope(file, normalized.document(), validatedScopes);
            String nativeId = file.scopeKey() + ":" + normalized.document().datasetId();
            String filename = file.filename().replace('\\', '/');
            String hash = LineageDigestUtils.sha256(content);
            if (read != null) {
                if (file.decision() != null) {
                    importConflictResolver.validateChoice(file, hash);
                }
                includePreparationDocuments(matches(file, normalized, nativeId, filename), proposed, persisted, aliases, names);
            }
            var selection = select(file, normalized, hash, nativeId, filename);
            if (selection != null) {
                prepareSelected(file, normalized, hash, nativeId, selection, budget);
            }
        }

        private void collectIssues(NormalizedDocument normalized) {
            if (dryRun) {
                for (var issue : normalized.issues()) {
                    if (validationIssues.size() < 100) {
                        validationIssues.add(issue);
                    }
                }
            }
        }

        private List<LineageStoredDocumentDO> matches(ImportFile file, NormalizedDocument normalized,
                String id, String filename) {
            var decision = file.decision();
            if (decision != null && "skip".equals(decision.action())) {
                return List.of();
            }
            if (decision != null && "update".equals(decision.action())) {
                return storedUpdateTarget(decision.targetId());
            }
            if (decision != null || !normalized.original().has("schema_version")) {
                var kind = decision == null ? LineageDocumentMatchDO.Kind.LEGACY : LineageDocumentMatchDO.Kind.NAME;
                return read.documentMatches(new LineageDocumentMatchDO(kind, file.scopeKey(), filename,
                        normalized.document().scriptName(), id));
            }
            return proposed.containsKey(id) ? List.of() : read.storedDocuments(List.of(id));
        }

        private List<LineageStoredDocumentDO> storedUpdateTarget(String target) {
            if (target == null || target.isBlank() || target.length() > 4096) {
                return List.of();
            }
            return read.storedDocuments(List.of(target));
        }

        private ImportConflictResolver.Selection select(ImportFile file, NormalizedDocument normalized,
                String hash, String id, String filename) {
            if (file.decision() == null) {
                if (normalized.original().has("schema_version")) {
                    return new ImportConflictResolver.Selection(id, filename, false, null);
                }
                return legacySelection(file, normalized, id, filename);
            }
            var selection = importConflictResolver.resolve(file, normalized, hash, id, proposed, persisted, names);
            if (selection.conflict() != null) {
                rememberConflict(selection.conflict());
                completeFile(file, "同名文件等待选择");
                return null;
            }
            if (selection.skip()) {
                unchanged++;
                completeFile(file, "文件相同或已选择跳过");
                return null;
            }
            return selection;
        }

        private void rememberConflict(Map<String, Object> conflict) {
            conflictBytes += 2L * conflict.toString().length();
            if (onDemand
                    && (importConflicts.size() >= 100
                            || conflictBytes > 4L * 1024 * 1024)) {
                throw new LineagePublicationLimitException("待处理导入冲突超过响应上限，请分批处理后重新校验");
            }
            importConflicts.add(conflict);
            if (!dryRun) {
                throw new LineageDataValidationException(
                        List.of(importConflictResolver.issue(importConflicts, false)));
            }
        }

        private ImportConflictResolver.Selection legacySelection(ImportFile file,
                NormalizedDocument normalized, String id, String filename) {
            List<String> alias =
                    legacyAlias(file.scopeKey(), filename, normalized.document().scriptName());
            Set<String> matches = aliases.getOrDefault(alias, Set.of());
            // 优先按完整路径匹配；历史文件移动目录后，只有身份唯一时才允许复用原文档。
            if (!proposed.containsKey(id) && !matches.isEmpty()) {
                if (matches.size() != 1) {
                    throw new LineageDataValidationException(
                            List.of(
                                    new LineageIssue(
                                            "AMBIGUOUS_DOCUMENT",
                                            "该文件对应多份历史记录，请保留原目录相对路径，或核对并清理旧版本后重试。",
                                            filename,
                                            "",
                                            LineageIssue.Severity.ERROR,
                                            Map.of(
                                                    "candidates",
                                                    matches.stream().sorted().toList()))));
                }
                id = matches.iterator().next();
                LineageStoredDocumentDO matched = proposed.get(id);
                if (matched != null) {
                    filename = matched.filename();
                }
            }
            // 预校验时也将本批次加入索引，确保预览与正式提交对重复文件采用相同判定。
            aliases.computeIfAbsent(alias, ignored -> new LinkedHashSet<>()).add(id);
            return new ImportConflictResolver.Selection(id, filename, false, null);
        }

        private void prepareSelected(ImportFile file, NormalizedDocument normalized, String hash,
                String nativeId, ImportConflictResolver.Selection selection, LineagePublicationBudget budget) {
            String id = selection.id();
            reserveTarget(file, nativeId, id);
            LineageStoredDocumentDO current = proposed.get(id);
            if (current != null && (current.hash().equals(hash) || current.original().equals(normalized.original()))) {
                unchanged++;
                completeFile(file, "文件未变化，已跳过");
                return;
            }
            if (current == null) {
                added++;
            } else {
                updated++;
            }
            if (!dryRun || file.decision() != null) {
                var replacement = storedDocument(file, normalized, hash, selection);
                proposed.put(id, replacement);
                names.changed(current, replacement);
                if (budget != null) {
                    budget.candidate(proposed);
                }
            }
            changed++;
            completeFile(file, "文件校验通过");
        }

        private void reserveTarget(ImportFile file, String nativeId, String id) {
            if (read != null && !id.equals(nativeId) && !proposed.containsKey(id)) {
                includePreparationDocuments(
                        read.storedDocuments(List.of(id)), proposed, persisted, aliases, names);
            }
            if (!batchIds.add(id)) {
                throw new LineageDataValidationException(
                        List.of(
                                new LineageIssue(
                                        "DUPLICATE_DATASET",
                                        file.decision() == null
                                                ? "同一条线同一批次存在重复文档，请只保留一个版本；分片文件应使用不同名称。"
                                                : "本批多份文件选择了同一更新目标，请改为新增独立来源或跳过其中一份。",
                                        file.filename(),
                                        "",
                                        LineageIssue.Severity.ERROR,
                                        Map.of(DATASET_ID_KEY, id))));
            }
        }

        private LineageStoredDocumentDO storedDocument(ImportFile file, NormalizedDocument normalized,
                String hash, ImportConflictResolver.Selection selection) {
            String id = selection.id();
            LineageDocumentDO graphDocument =
                    graphDocument(id, normalized.document(), file.scopeKey());
            if (file.scope() != null) {
                Map<String, Object> owned = new LinkedHashMap<>(graphDocument.metadata());
                owned.put(APPLICATION_KEY, file.scope().application());
                owned.put(IMPORT_SCHEMA_KEY, file.scope().schema());
                owned.remove("import_schemas");
                if (file.scope().schema().isBlank()) {
                    owned.put(
                            "import_schemas",
                            List.copyOf(targetSchemas(normalized.document())));
                }
                owned.put(IDENTITY_VERSION_KEY, 2);
                graphDocument =
                        new LineageDocumentDO(
                                graphDocument.schemaVersion(),
                                graphDocument.datasetId(),
                                graphDocument.scriptName(),
                                graphDocument.derivations(),
                                owned);
            }
            List<LineageIssue> issues = new ArrayList<>();
            for (LineageIssue issue : normalized.issues()) {
                issues.add(documentIssue(issue, id));
            }
            return new LineageStoredDocumentDO(
                            id,
                            file.scopeKey(),
                            selection.filename(),
                            hash,
                            normalized.original(),
                            graphDocument,
                            issues,
                            Instant.now());
        }

        private Map<String, Object> finish() {
            boolean rebuild = !dryRun && changed > 0;
            checkpoint();
            LineageSnapshot candidate = rebuild ? build(proposed, progress) : state();
            if (onDemand && !dryRun && !rebuild) {
                graphStats(candidate, false);
                graphStats(candidate, true);
            }
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            ImportBatch batch =
                    new ImportBatch(
                            activeWrite == null
                                    ? UUID.randomUUID().toString()
                                    : activeWrite.operationId(),
                            changed,
                            unchanged,
                            files.size(),
                            elapsed,
                            Instant.now());
            candidate = publishBatch(candidate, batch);
            return buildReport(candidate, batch, rebuild);
        }

        private LineageSnapshot publishBatch(LineageSnapshot candidate, ImportBatch batch) {
            if (!dryRun && changed > 0) {
                candidate = commit(candidate, batch, progress, added, updated);
                try {
                    progress.accept(new ImportProgress("committing", 0, 0, "", "数据已提交，正在更新查询视图"));
                } finally {
                    install(candidate);
                    checked(candidate.revision(), "");
                }
            } else if (!dryRun && operationId.get() != null) {
                prepareTaskResult(candidate, batch, 0, 0, false);
                WriteLease lease = activeWrite.prepareCommit();
                publish(() -> repository.recordUnchanged(lease, state().revision()));
            }
            return candidate;
        }

        private Map<String, Object> buildReport(LineageSnapshot candidate, ImportBatch batch, boolean rebuild) {
            Map<String, Object> report =
                    read == null
                            ? report(candidate, batch, dryRun)
                            : report(
                                    candidate,
                                    batch,
                                    dryRun,
                                    read.records(
                                                    new LineageRecordQueryDO(
                                                            LineageRecordQueryDO.Kind.STATS,
                                                            "mapped",
                                                            "",
                                                            "",
                                                            "",
                                                            "",
                                                            "",
                                                            "",
                                                            0,
                                                            1))
                                            .items()
                                            .get(0)
                                            .detail());
            report.put("added", added);
            report.put("updated", updated);
            report.put("skipped_empty", skippedEmptyFiles.size());
            report.put("skipped_empty_files", List.copyOf(skippedEmptyFiles));
            report.put(
                    ISSUES_RETURNED_KEY,
                    dryRun
                            ? Math.min(100, validationIssues.size())
                            : ((Number) graphStats(candidate, true).get(ISSUES_KEY)).longValue());
            if (dryRun) {
                if (!importConflicts.isEmpty()) {
                    validationIssues.add(0, importConflictResolver.issue(importConflicts, true));
                }
                report.put(ISSUES_KEY, validationIssues.stream().limit(100).toList());
                report.put(ISSUES_RETURNED_KEY, Math.min(100, validationIssues.size()));
            }
            report.put(
                    "validation_scope", dryRun ? "document_structure_and_semantics" : "merged_graph");
            report.put("stats_scope", "current_committed_graph");
            report.put("graph_analysis_pending", dryRun && changed > 0);
            report.put("graph_rebuilt", rebuild);
            report.put("elapsed_millis", (System.nanoTime() - started) / 1_000_000L);
            return report;
        }
    }

    private boolean emptyImportContent(String content) {
        if (content == null) {
            return false;
        }
        for (int index = content.startsWith("\uFEFF") ? 1 : 0; index < content.length(); ) {
            int character = content.codePointAt(index);
            if (!Character.isWhitespace(character)) {
                return false;
            }
            index += Character.charCount(character);
        }
        return true;
    }

    private void includePreparationDocuments(
            List<LineageStoredDocumentDO> rows,
            Map<String, LineageStoredDocumentDO> proposed,
            Set<String> persisted,
            Map<List<String>, Set<String>> aliases,
            ImportConflictResolver.Index names) {
        for (var row : rows) {
            persisted.add(row.id());
            var previous = proposed.putIfAbsent(row.id(), row);
            if (names != null && previous == null) {
                names.changed(null, row);
            }
            if (!row.hasOriginalSchemaVersion() && !row.id().contains(INDEPENDENT_ID_MARKER)) {
                aliases.computeIfAbsent(
                                legacyAlias(
                                        row.line(), row.filename(), row.normalized().scriptName()),
                                ignored -> new LinkedHashSet<>())
                        .add(row.id());
            }
        }
    }

    @Override
    public synchronized LineageWriteResultDTO deleteDocuments(LineageDocumentIds selection) {
        return mutate(
                () -> LineageResponseConverter.writeResult(deleteDocumentsInternal(selection)));
    }

    private Map<String, Object> deleteDocumentsInternal(LineageDocumentIds selection) {
        Map<String, LineageStoredDocumentDO> proposed = workingDocuments();
        int changed = 0;
        for (String id : selection.ids()) {
            if (proposed.remove(id) != null) {
                changed++;
            }
        }
        if (changed == 0) {
            return result(
                    CHANGED_KEY,
                    0,
                    STATS_KEY,
                    graphStats(state(), false),
                    REVISION_KEY,
                    state().revision());
        }
        LineageSnapshot candidate = build(proposed);
        ImportBatch batch =
                new ImportBatch(
                        activeWrite.operationId(),
                        changed,
                        0,
                        selection.ids().size(),
                        0L,
                        Instant.now());
        candidate = commit(candidate, batch, ignored -> {}, 0, 0);
        install(candidate);
        checked(candidate.revision(), "");
        return result(
                CHANGED_KEY,
                changed,
                STATS_KEY,
                candidate.mapped().stats(),
                REVISION_KEY,
                candidate.revision());
    }

    @Override
    public synchronized LineageReassignmentPreviewDTO previewReassignment(
            List<LineageDocumentSelectionParam> selection, BusinessLine targetLine) {
        if (targetLine == null) {
            throw new IllegalArgumentException("Target business line is required");
        }
        if (state().catalog().metadata().enabled()) {
            throw new IllegalArgumentException("请选择目标应用");
        }
        return previewReassignmentInternal(selection, targetLine.code(), null);
    }

    @Override
    public synchronized LineageReassignmentPreviewDTO previewScopedReassignment(
            List<LineageDocumentSelectionParam> selection, ImportScope scope) {
        resolveImportScope(scope.application(), scope.schema(), scope.catalogVersion());
        return previewReassignmentInternal(selection, scope.key(), scope);
    }

    private LineageReassignmentPreviewDTO previewReassignmentInternal(
            List<LineageDocumentSelectionParam> selection, String target, ImportScope scope) {
        if (detailReads() && publicationState.get() == null) {
            return documentReads()
                    .readForPreparation(
                            state().revision(), publicationLimits,
                            read -> previewReassignmentInternal(selection, target, scope, read));
        }
        return previewReassignmentInternal(selection, target, scope, null);
    }

    private LineageReassignmentPreviewDTO previewReassignmentInternal(
            List<LineageDocumentSelectionParam> selection,
            String target,
            ImportScope scope,
            LineageReadRepository.ReadSession read) {
        validateReassignmentSelection(selection);
        var preview = new ReassignmentPreview(read == null ? state().documents() : Map.of(), read);
        for (var selected : selection) {
            preview.inspect(selected, target, scope);
        }
        String token = previewToken(selection, scope == null ? target : target + ":" + scope.catalogVersion(), read);
        return preview.resultFor(target, token);
    }

    private void validateReassignmentSelection(List<LineageDocumentSelectionParam> selection) {
        if (selection == null || selection.isEmpty()) {
            throw new IllegalArgumentException("Select at least one document");
        }
        Set<String> selected = new java.util.HashSet<>();
        for (LineageDocumentSelectionParam item : selection) {
            if (item == null || missingSelectionValue(item.datasetId()) || missingSelectionValue(item.hash())) {
                throw new IllegalArgumentException("Document ID and hash are required");
            }
            if (!selected.add(item.datasetId())) {
                throw new IllegalArgumentException("Document selection contains duplicates");
            }
        }
    }

    private boolean missingSelectionValue(String value) {
        return value == null || value.isBlank();
    }


    private final class ReassignmentPreview {
        private final Map<String, LineageStoredDocumentDO> documents;
        private final LineageReadRepository.ReadSession read;
        private final Map<List<String>, Set<String>> aliases;
        private final Set<String> destinations = new java.util.HashSet<>();
        private final List<Map<String, Object>> items = new ArrayList<>();
        private int changed;
        private int unchanged;
        private int conflicts;
        private int stale;
        private int missing;

        private ReassignmentPreview(Map<String, LineageStoredDocumentDO> documents, LineageReadRepository.ReadSession read) {
            this.documents = documents;
            this.read = read;
            aliases = legacyAliases(documents);
        }

        private void inspect(LineageDocumentSelectionParam selectedItem, String target, ImportScope scope) {
            LineageStoredDocumentDO current = documents.get(selectedItem.datasetId());
            if (read != null) {
                var found = read.storedDocuments(List.of(selectedItem.datasetId()));
                current = found.isEmpty() ? null : found.get(0);
            }
            if (current == null) {
                addItem(selectedItem, null, target, "", "missing", "文件不存在或已删除");
                missing++;
                return;
            }
            if (!current.hash().equals(selectedItem.hash())) {
                addItem(selectedItem, current, target, "", STALE_KEY, "文件内容已变化，请刷新后重试");
                stale++;
                return;
            }
            if (scope != null) {
                try {
                    target = reassignmentScope(current, scope).key();
                } catch (IllegalArgumentException invalid) {
                    String reason = invalid.getMessage();
                    if (reason != null) {
                        addItem(selectedItem, current, target, "", "conflict", reason);
                        conflicts++;
                        return;
                    }
                }
            }
            if (current.line().equals(target)) {
                addItem(selectedItem, current, target, current.id(), UNCHANGED_KEY, "已经属于目标归属");
                unchanged++;
                return;
            }
            inspectDestination(selectedItem, current, target);
        }

        private void inspectDestination(LineageDocumentSelectionParam selectedItem, LineageStoredDocumentDO current, String target) {
            String destination = target + ":" + nativeDatasetId(current);
            List<String> alias =
                    current.hasOriginalSchemaVersion() || current.id().contains(INDEPENDENT_ID_MARKER)
                            ? null
                            : legacyAlias(
                                    target,
                                    current.filename(),
                                    current.normalized().scriptName());
            boolean occupied = read == null ? documents.containsKey(destination)
                    : occupiedDestination(alias, current, target, destination);
            if (occupied || !destinations.add(destination)
                    || (alias != null && !aliases.getOrDefault(alias, Set.of()).isEmpty())) {
                addItem(selectedItem, current, target, destination, "conflict", "目标归属或本次选择中已存在同一文档，请核对重复版本");
                conflicts++;
                return;
            }
            if (alias != null) {
                aliases.computeIfAbsent(alias, ignored -> new LinkedHashSet<>()).add(current.id());
            }
            addItem(selectedItem, current, target, destination, CHANGED_KEY, "可以更正");
            changed++;
        }

        private boolean occupiedDestination(List<String> alias, LineageStoredDocumentDO current, String target, String destination) {
            var rows =
                    alias == null
                            ? read.storedDocuments(List.of(destination))
                            : read.documentMatches(
                                    new LineageDocumentMatchDO(
                                            LineageDocumentMatchDO.Kind.LEGACY,
                                            target,
                                            current.filename(),
                                            current.normalized().scriptName(),
                                            destination));
            return !rows.isEmpty();
        }

        private void addItem(LineageDocumentSelectionParam selectedItem, LineageStoredDocumentDO current,
                String target, String destination, String status, String reason) {
            items.add(
                    result(
                            DATASET_ID_KEY,
                            selectedItem.datasetId(),
                            "destination_id",
                            destination,
                            "status",
                            status,
                            "hash",
                            selectedItem.hash(),
                            "filename",
                            current == null ? "" : current.filename(),
                            "from_line",
                            current == null ? "" : current.line(),
                            "to_line",
                            target,
                            "reason",
                            reason));
        }

        private LineageReassignmentPreviewDTO resultFor(String target, String token) {
            return LineageResponseConverter.reassignmentPreview(
                    result(
                            TARGET_LINE_KEY,
                            target,
                            TOTAL_KEY,
                            items.size(),
                            CHANGED_KEY,
                            changed,
                            UNCHANGED_KEY,
                            unchanged,
                            "conflicts",
                            conflicts,
                            STALE_KEY,
                            stale,
                            "missing",
                            missing,
                            "can_apply",
                            changed > 0 && conflicts == 0 && stale == 0 && missing == 0,
                            PREVIEW_TOKEN_KEY,
                            token,
                            ITEMS_KEY,
                            items));
        }
    }

    private ImportScope reassignmentScope(LineageStoredDocumentDO document, ImportScope requested) {
        Set<String> schemas = targetSchemas(document.normalized());
        if (requested.schema().isBlank()) {
            var metadata = document.normalized().metadata();
            if (schemas.size() > 1 && List.copyOf(schemas).equals(metadata.get("import_schemas"))
                    && "".equals(metadata.get(IMPORT_SCHEMA_KEY))
                    && metadata.get(APPLICATION_KEY) instanceof String originalApp
                    && document.line().equals(new ImportScope(originalApp, "", requested.catalogVersion()).key())) {
                return requested;
            }
            if (schemas.size() != 1) {
                throw new IllegalArgumentException("文件目标 schema 无法唯一识别，请核对原始 JSON");
            }
            return new ImportScope(
                    requested.application(), schemas.iterator().next(), requested.catalogVersion());
        }
        if (schemas.stream().anyMatch(schema -> !schema.equals(requested.schema()))) {
            throw new IllegalArgumentException("目标引用 schema 与所选 schema 不一致，不能改写原始引用");
        }
        return requested;
    }

    public synchronized LineageWriteResultDTO reassign(
            List<LineageDocumentSelectionParam> selection,
            BusinessLine targetLine,
            String previewToken) {
        return reassign(selection, targetLine, previewToken, ignored -> {});
    }

    synchronized LineageWriteResultDTO reassign(
            List<LineageDocumentSelectionParam> selection,
            BusinessLine targetLine,
            String previewToken,
            Consumer<ImportProgress> progress) {
        progress.accept(new ImportProgress(PHASE_VALIDATING, 0, 0, "", "正在读取当前数据并核对文件归属"));
        return mutate(
                () ->
                        LineageResponseConverter.writeResult(
                                reassignInternal(
                                        selection, targetLine, null, previewToken, progress)));
    }

    /** 任务登记前先按当前快照检查；正式写入时还要在写会话内重新检查，防止预览后状态变化。 */
    public synchronized LineageReassignmentPreviewDTO validateReassignment(
            List<LineageDocumentSelectionParam> selection,
            BusinessLine targetLine,
            String previewToken) {
        LineageReassignmentPreviewDTO preview = previewReassignment(selection, targetLine);
        if (!preview.previewToken().equals(previewToken)) {
            throw new IllegalArgumentException(
                    "Document state changed; preview the reassignment again");
        }
        if (!Boolean.TRUE.equals(preview.canApply())) {
            throw new IllegalArgumentException(
                    "Document reassignment contains conflicts or stale selections");
        }
        return preview;
    }

    public synchronized LineageReassignmentPreviewDTO validateScopedReassignment(
            List<LineageDocumentSelectionParam> selection, ImportScope scope, String token) {
        var preview = previewScopedReassignment(selection, scope);
        if (!preview.previewToken().equals(token) || !Boolean.TRUE.equals(preview.canApply())) {
            throw new IllegalArgumentException("目录或文档已变化，或存在冲突，请重新检查更正");
        }
        return preview;
    }

    public synchronized LineageWriteResultDTO reassignScoped(
            List<LineageDocumentSelectionParam> selection, ImportScope scope, String token) {
        return reassignScoped(selection, scope, token, ignored -> {});
    }

    synchronized LineageWriteResultDTO reassignScoped(
            List<LineageDocumentSelectionParam> selection,
            ImportScope scope,
            String token,
            Consumer<ImportProgress> progress) {
        progress.accept(new ImportProgress(PHASE_VALIDATING, 0, 0, "", "正在读取当前数据并核对文件归属"));
        return mutate(
                () ->
                        LineageResponseConverter.writeResult(
                                reassignInternal(selection, null, scope, token, progress)));
    }

    private Map<String, Object> reassignInternal(
            List<LineageDocumentSelectionParam> selection,
            BusinessLine targetLine,
            ImportScope scope,
            String previewToken,
            Consumer<ImportProgress> progress) {
        LineageReassignmentPreviewDTO preview =
                scope == null
                        ? validateReassignment(selection, targetLine, previewToken)
                        : validateScopedReassignment(selection, scope, previewToken);
        String target = scope == null ? targetLine.code() : scope.key();
        List<LineageReassignmentItemDTO> items = preview.items();
        Map<String, LineageStoredDocumentDO> proposed = workingDocuments();
        for (LineageReassignmentItemDTO item : items) {
            if (!CHANGED_KEY.equals(item.status())) {
                continue;
            }
            String oldId = item.datasetId();
            String newId = item.destinationId();
            LineageStoredDocumentDO current = proposed.remove(oldId);
            String destinationTarget = item.toLine();
            LineageDocumentDO moved = graphDocument(newId, current.normalized(), destinationTarget);
            if (scope != null) {
                moved = withScope(moved, reassignmentScope(current, scope));
                Map<String, Object> origin = new LinkedHashMap<>(moved.metadata());
                origin.putIfAbsent(
                        "original_ownership",
                        Map.of("document_id", oldId, "scope", current.line()));
                moved =
                        new LineageDocumentDO(
                                moved.schemaVersion(),
                                moved.datasetId(),
                                moved.scriptName(),
                                moved.derivations(),
                                origin);
            }
            List<LineageIssue> movedIssues = new ArrayList<>();
            for (LineageIssue issue : current.issues()) {
                movedIssues.add(documentIssue(issue, newId));
            }
            proposed.put(
                    newId,
                    current.relocated(newId, destinationTarget, moved, movedIssues, Instant.now()));
        }
        progress.accept(
                new ImportProgress(
                        PHASE_VALIDATING, selection.size(), selection.size(), "", "文件归属核对完成"));
        LineageSnapshot candidate = build(proposed, progress);
        int changed = preview.changed().intValue();
        int unchanged = preview.unchanged().intValue();
        ImportBatch batch =
                new ImportBatch(
                        activeWrite.operationId(),
                        changed,
                        unchanged,
                        selection.size(),
                        0L,
                        Instant.now());
        candidate = commit(candidate, batch, progress, 0, changed, scope != null);
        install(candidate);
        checked(candidate.revision(), "");
        return result(
                CHANGED_KEY,
                changed,
                UNCHANGED_KEY,
                unchanged,
                STATS_KEY,
                candidate.mapped().stats(),
                TARGET_LINE_KEY,
                target,
                REVISION_KEY,
                candidate.revision());
    }

    LineageDocumentsDTO documents(
            String line, String application, String query, int offset, int limit) {
        LineagePages.validate(offset, limit, 200);
        LineageSnapshot current = snapshot();
        String requestedApplication =
                application == null || application.isBlank()
                        ? ""
                        : DqcMetadataCatalog.application(application);
        String needle = text(query).trim().toUpperCase(java.util.Locale.ROOT);
        if (detailReads()) {
            var selected =
                    new LineageDocumentQueryDO(line, requestedApplication, needle, offset, limit);
            return documentReads()
                    .read(
                            current.revision(),
                            session -> {
                                var page = session.documents(selected);
                                return LineageResponseConverter.documents(
                                        result(
                                                TOTAL_KEY,
                                                page.total(),
                                                "all_total",
                                                page.allTotal(),
                                                "offset",
                                                page.offset(),
                                                REVISION_KEY,
                                                session.revision(),
                                                ITEMS_KEY,
                                                page.items().stream()
                                                        .map(LineageProjectionRecordDO::detail)
                                                        .toList()),
                                        limit);
                            });
        }
        List<LineageStoredDocumentDO> rows =
                current.documents().values().stream()
                        .filter(
                                item ->
                                        line == null
                                                || line.isBlank()
                                                || item.line().equalsIgnoreCase(line))
                        .filter(
                                item ->
                                        requestedApplication.isBlank()
                                                || requestedApplication.equals(
                                                        item.normalized()
                                                                .metadata()
                                                                .get(APPLICATION_KEY)))
                        .filter(
                                item ->
                                        needle.isBlank()
                                                || item.id()
                                                        .toUpperCase(java.util.Locale.ROOT)
                                                        .contains(needle)
                                                || item.filename()
                                                        .toUpperCase(java.util.Locale.ROOT)
                                                        .contains(needle)
                                                || item.normalized()
                                                        .scriptName()
                                                        .toUpperCase(java.util.Locale.ROOT)
                                                        .contains(needle))
                        .sorted(Comparator.comparing(LineageStoredDocumentDO::id))
                        .toList();
        return LineageResponseConverter.documents(
                result(
                        TOTAL_KEY,
                        rows.size(),
                        "all_total",
                        current.documents().size(),
                        "offset",
                        offset,
                        REVISION_KEY,
                        current.revision(),
                        ITEMS_KEY,
                        rows.stream()
                                .skip(Math.max(0, offset))
                                .limit(Math.max(0, limit))
                                .map(this::manifest)
                                .toList()),
                limit);
    }

    @Override
    public LineageDocumentDetailDTO document(String id, boolean original) {
        if (detailReads()) {
            return documentReads()
                    .read(
                            snapshot().revision(),
                            session ->
                                    LineageResponseConverter.documentDetail(
                                            session.document(id, original).detail()));
        }
        LineageStoredDocumentDO item = snapshot().documents().get(id);
        if (item == null) {
            throw new IllegalArgumentException("Unknown document: " + id);
        }
        return LineageResponseConverter.documentDetail(
                original
                        ? result(DATASET_ID_KEY, id, CONTENT_KEY, item.original())
                        : result(
                                "manifest",
                                manifest(item),
                                CONTENT_KEY,
                                item.normalized(),
                                ISSUES_KEY,
                                item.issues()));
    }

    @Override
    public TableNameMapper tableNameMapper() {
        return catalogState().catalog().mapper();
    }

    private LineageReadRepository documentReads() {
        if (readRepository == null) {
            throw new IllegalStateException("文档按需读取仓储未配置");
        }
        return readRepository;
    }

    @Override
    public LineageCatalogDTO catalogs() {
        LineageSnapshot current = catalogState();
        return LineageResponseConverter.catalog(
                result(
                        VERSION_KEY,
                        current.catalogVersion(),
                        "fingerprint",
                        current.catalog().fingerprint(),
                        CONTENT_KEY,
                        current.catalog().content(),
                        "name_dictionary",
                        current.catalog().dictionary().summary(),
                        "table_mapping",
                        current.catalog().mapper().summary()));
    }

    @Override
    public synchronized LineageCatalogPreviewDTO previewCatalog(Map<String, Object> patch) {
        LineageSnapshot current = catalogState();
        CatalogBundle next = current.catalog().merge(patch);
        return LineageResponseConverter.catalogPreview(
                catalogPreview(
                        current, next, "patch:" + patch.getOrDefault("note", "Catalog patch")));
    }

    @Override
    public synchronized LineageCatalogPublicationDTO publishCatalog(
            Map<String, Object> patch, String previewToken) {
        if (patch == null) {
            throw new IllegalArgumentException("Catalog patch is required");
        }
        String note = String.valueOf(patch.getOrDefault("note", "Catalog patch"));
        return mutate(
                () ->
                        LineageResponseConverter.catalogPublication(
                                publishCatalog(
                                        state().catalog().merge(patch),
                                        "patch:" + note,
                                        previewToken,
                                        note)));
    }

    private Map<String, Object> catalogPreview(
            LineageSnapshot current, CatalogBundle next, String purpose) {
        String documentHash;
        if (detailReads()) {
            documentHash =
                    documentReads().read(current.revision(), read -> read.documentFingerprint(""));
        } else {
            String documents =
                    current.documents().values().stream()
                            .sorted(Comparator.comparing(LineageStoredDocumentDO::id))
                            .map(item -> item.id() + "\0" + item.hash())
                            .collect(java.util.stream.Collectors.joining("\n"));
            documentHash = LineageDigestUtils.sha256(documents);
        }
        String token =
                LineageDigestUtils.sha256(
                        purpose
                                + "\0"
                                + current.catalogVersion()
                                + "\0"
                                + current.catalog().fingerprint()
                                + "\0"
                                + next.fingerprint()
                                + "\0"
                                + documentHash);
        return result(
                VERSION_KEY,
                current.catalogVersion(),
                PREVIEW_TOKEN_KEY,
                token,
                CHANGED_KEY,
                !current.catalog().fingerprint().equals(next.fingerprint()),
                "diff",
                current.catalog().differences(next),
                "name_entries",
                next.dictionary().entries().size(),
                "mapping_entries",
                next.mapper().mappings().size());
    }

    private Map<String, Object> publishCatalog(
            CatalogBundle next, String purpose, String token, String note) {
        LineageSnapshot current = state();
        Map<String, Object> preview = catalogPreview(current, next, purpose);
        if (!preview.get(PREVIEW_TOKEN_KEY).equals(token)) {
            throw new IllegalStateException(
                    "Catalog or documents changed, or preview token is missing; preview again");
        }
        if (!Boolean.TRUE.equals(preview.get(CHANGED_KEY))) {
            return result(
                    CHANGED_KEY,
                    false,
                    VERSION_KEY,
                    state().catalogVersion(),
                    PREVIEW_KEY,
                    preview,
                    REVISION_KEY,
                    state().revision());
        }
        if (onDemand) {
            var prepared =
                    build(
                            current.documents(),
                            ignored -> {},
                            next,
                            current.catalogVersion() + 1,
                            current.revision());

            var lease = activeWrite.prepareCommit();
            var published =
                    publish(
                            () ->
                                    repository.publishCatalog(
                                            next,
                                            note,
                                            lease,
                                            current.revision(),
                                            prepared.mapped(),
                                            this::checkpoint));
            var candidate = prepared.withRevision(published);
            install(candidate);
            checked(published, "");
            return result(
                    CHANGED_KEY,
                    true,
                    VERSION_KEY,
                    candidate.catalogVersion(),
                    PREVIEW_KEY,
                    preview,
                    REVISION_KEY,
                    published);
        }
        boolean mappingsChanged =
                !current.catalog().content().get(MAPPINGS_KEY).equals(next.content().get(MAPPINGS_KEY));
        MappedLineageGraph mapped =
                mappingsChanged
                        ? new MappedLineageGraph(
                                current.raw(), next.mapper(), next.dictionary(), next.metadata())
                        : current.mapped().withMetadata(next.dictionary(), next.metadata());
        LineageSnapshot candidate =
                new LineageSnapshot(
                        current.raw(),
                        mapped,
                        current.documents(),
                        next,
                        current.catalogVersion() + 1,
                        current.revision());
        WriteLease lease = activeWrite.prepareCommit();
        DatabaseRevision published =
                publish(
                        () ->
                                usesQueryProjection()
                                        ? repository.publishCatalog(
                                                next, note, lease, current.revision(), mapped)
                                        : repository.publishCatalog(
                                                next, note, lease, current.revision()));
        candidate = candidate.withRevision(published);
        install(candidate);
        checked(published, "");
        return result(
                CHANGED_KEY,
                true,
                VERSION_KEY,
                candidate.catalogVersion(),
                PREVIEW_KEY,
                preview,
                REVISION_KEY,
                candidate.revision());
    }

    private boolean usesQueryProjection() {
        return onDemand || mappedReadEnabled || detailReadEnabled || businessReadEnabled;
    }

    @Override
    public void close() {
        repository.close();
    }

    private LineageSnapshot build(Map<String, LineageStoredDocumentDO> documents) {
        return build(documents, ignored -> {});
    }

    private LineageSnapshot build(
            Map<String, LineageStoredDocumentDO> documents, Consumer<ImportProgress> progress) {
        return build(
                documents,
                progress,
                state().catalog(),
                state().catalogVersion(),
                state().revision());
    }

    private LineageSnapshot build(
            Map<String, LineageStoredDocumentDO> documents,
            Consumer<ImportProgress> progress,
            CatalogBundle catalog,
            long catalogVersion,
            DatabaseRevision revision) {
        var budget = publicationBudget.get();
        if (budget != null) {
            budget.candidate(documents);
        }
        long started = System.nanoTime();
        logMemory("build-start", started, documents.size());
        progress.accept(new ImportProgress("building", 0, 0, "", "正在分析 SQL 和字段关系"));
        List<LineageStoredDocumentDO> ordered =
                documents.values().stream()
                        .sorted(Comparator.comparing(LineageStoredDocumentDO::id))
                        .toList();
        List<LineageDocumentDO> graphDocuments =
                ordered.stream()
                        .map(LineageStoredDocumentDO::normalized)
                        .map(this::scopedGraphDocument)
                        .toList();
        List<LineageIssue> issues = new java.util.ArrayList<>();
        for (LineageStoredDocumentDO item : ordered) {
            issues.addAll(item.issues());
        }
        LineageGraph raw = new LineageGraph(graphDocuments, issues, valueLineageDecider);
        checkpoint();
        logMemory("raw-built", started, documents.size());
        progress.accept(new ImportProgress("building", 0, 0, "", "正在处理表映射和业务标签"));
        MappedLineageGraph mapped =
                new MappedLineageGraph(
                        raw, catalog.mapper(), catalog.dictionary(), catalog.metadata());
        checkpoint();
        logMemory("mapped-built", started, documents.size());
        Map<String, LineageStoredDocumentDO> immutable = new java.util.LinkedHashMap<>();
        for (LineageStoredDocumentDO item : ordered) {
            immutable.put(item.id(), item);
        }
        return new LineageSnapshot(raw, mapped, immutable, catalog, catalogVersion, revision);
    }

    private Map<String, LineageStoredDocumentDO> workingDocuments() {
        var budget = publicationBudget.get();
        return budget == null
                ? new LinkedHashMap<>(state().documents())
                : budget.workingCopy(state().documents());
    }

    private static void logMemory(String stage, long started, int documents) {
        Runtime runtime = Runtime.getRuntime();
        LOG.info(
                "Lineage snapshot stage={} documents={} elapsed_ms={} heap_used_mib={} heap_committed_mib={} heap_max_mib={}",
                stage,
                documents,
                (System.nanoTime() - started) / 1_000_000L,
                (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024,
                runtime.totalMemory() / 1024 / 1024,
                runtime.maxMemory() / 1024 / 1024);
    }

    private LineageDocumentDO graphDocument(String id, LineageDocumentDO source, String line) {
        Map<String, Object> metadata = new LinkedHashMap<>(source.metadata());
        metadata.put("business_line", line);
        metadata.remove(APPLICATION_KEY);
        metadata.remove(IMPORT_SCHEMA_KEY);
        metadata.remove(IDENTITY_VERSION_KEY);
        // 规范文档 ID 在目录移动或多次更正业务归属后保持稳定。
        metadata.put("original_dataset_id", id.substring(id.indexOf(':') + 1));
        return new LineageDocumentDO(
                source.schemaVersion(), id, source.scriptName(), source.derivations(), metadata);
    }

    @Override
    public ImportScope resolveImportScope(String application, String schema, Long version) {
        // 任务登记读取一份不可变目录，避免等待其他发布操作的数据库提交。
        // 实际导入在写入前，仍会基于本次发布状态再次校验。
        var current = state();
        if (scopeUnspecified(application, schema, version)
                && !current.catalog().metadata().enabled() && dqcRepository == null) {
            return null;
        }
        if (version == null) {
            throw new IllegalArgumentException("请选择应用，并提供目录版本");
        }
        var scope = new ImportScope(application, schema, version);
        if (version != current.catalogVersion()) {
            throw new IllegalStateException("目录已变化，请刷新应用目录后重新校验");
        }
        // 应用选择与页面共用当前 DQC 来源；中文名仍按显式刷新后发布的目录读取。
        if (!applications().contains(scope.application())) {
            throw new IllegalArgumentException("应用不在当前 DQC 数据中：" + scope.application());
        }
        return scope;
    }

    private boolean scopeUnspecified(String application, String schema, Long version) {
        return missingSelectionValue(application) && missingSelectionValue(schema) && version == null;
    }

    private LineageDocumentDO withScope(LineageDocumentDO source, ImportScope scope) {
        Map<String, Object> metadata = new LinkedHashMap<>(source.metadata());
        metadata.put(APPLICATION_KEY, scope.application());
        metadata.put(IMPORT_SCHEMA_KEY, scope.schema());
        metadata.put(IDENTITY_VERSION_KEY, 2);
        return new LineageDocumentDO(
                source.schemaVersion(),
                source.datasetId(),
                source.scriptName(),
                source.derivations(),
                metadata);
    }

    private ImportFile validateScope(
            ImportFile file,
            LineageDocumentDO document,
            Map<ImportScope, ImportScope> validatedScopes) {
        if (file.scope() == null) {
            if (state().catalog().metadata().enabled() || dqcRepository != null) {
                throw new IllegalArgumentException("DQC 导入必须选择应用");
            }
            return file;
        }
        var scope =
                validatedScopes.computeIfAbsent(
                        file.scope(),
                        input ->
                                resolveImportScope(
                                        input.application(),
                                        input.schema(),
                                        input.catalogVersion()));
        if (scope.schema().isBlank()) {
            Set<String> schemas = targetSchemas(document);
            if (schemas.isEmpty()) {
                throw new IllegalArgumentException("文件没有目标 schema：" + file.filename());
            }
            if (schemas.size() == 1) {
                scope =
                        new ImportScope(
                                scope.application(),
                                schemas.iterator().next(),
                                scope.catalogVersion());
            }
        }
        for (var derivation : document.derivations()) {
            var target = QualifiedReference.parse(derivation.target());
            if (!scope.schema().isBlank() && !target.schema().equals(scope.schema())) {
                throw new IllegalArgumentException(
                        "目标 schema 与导入选择不一致：" + file.filename() + " / " + derivation.target());
            }
            derivation.sources().stream()
                    .filter(source -> source.ref() != null)
                    .forEach(source -> QualifiedReference.parse(source.ref()));
        }
        return new ImportFile(
                file.line(),
                file.filename(),
                file.content(),
                file.stagedPath(),
                scope,
                file.decision(),
                file.expectedSha256(),
                file.expectedBytes(),
                file.storageKey(),
                file.fileRepository());
    }

    private Set<String> targetSchemas(LineageDocumentDO document) {
        Set<String> schemas = new java.util.TreeSet<>();
        for (var derivation : document.derivations()) {
            schemas.add(QualifiedReference.parse(derivation.target()).schema());
        }
        return schemas;
    }

    private LineageDocumentDO scopedGraphDocument(LineageDocumentDO source) {
        String app = text(source.metadata().get(APPLICATION_KEY));
        if (app.isBlank()) {
            return source;
        }
        var derivations =
                source.derivations().stream()
                        .map(
                                item ->
                                        new Derivation(
                                                ScopedReference.encode(app, item.target()),
                                                item.sources().stream()
                                                        .map(
                                                                input ->
                                                                        input.ref() == null
                                                                                ? input
                                                                                : LineageSource
                                                                                        .column(
                                                                                                ScopedReference
                                                                                                        .encode(
                                                                                                                app,
                                                                                                                input
                                                                                                                        .ref()),
                                                                                                input
                                                                                                        .path()))
                                                        .toList(),
                                                item.transformLogic(),
                                                item.metadata()))
                        .toList();
        return new LineageDocumentDO(
                source.schemaVersion(),
                source.datasetId(),
                source.scriptName(),
                derivations,
                source.metadata());
    }

    private Map<List<String>, Set<String>> legacyAliases(
            Map<String, LineageStoredDocumentDO> documents) {
        Map<List<String>, Set<String>> aliases = new LinkedHashMap<>();
        for (LineageStoredDocumentDO item : documents.values()) {
            if (!item.hasOriginalSchemaVersion() && !item.id().contains(INDEPENDENT_ID_MARKER)) {
                aliases.computeIfAbsent(
                                legacyAlias(
                                        item.line(),
                                        item.filename(),
                                        item.normalized().scriptName()),
                                ignored -> new LinkedHashSet<>())
                        .add(item.id());
            }
        }
        return aliases;
    }

    private List<String> legacyAlias(String line, String filename, String scriptName) {
        return List.of(line.toLowerCase(Locale.ROOT), basename(filename), basename(scriptName));
    }

    private String basename(String value) {
        String path = value.replace('\\', '/');
        return path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }

    private String nativeDatasetId(LineageStoredDocumentDO document) {
        int independent = document.id().indexOf(INDEPENDENT_ID_MARKER);
        if (independent >= 0) {
            return document.id().substring(independent + 1);
        }
        Object original = document.normalized().metadata().get("original_dataset_id");
        if (original != null && !text(original).isBlank()) {
            return text(original);
        }
        int separator = document.id().indexOf(':');
        return separator < 0 ? document.id() : document.id().substring(separator + 1);
    }

    private String previewToken(
            List<LineageDocumentSelectionParam> selection,
            String targetLine,
            LineageReadRepository.ReadSession read) {
        List<String> values = new ArrayList<>();
        values.add(targetLine);
        selection.stream()
                .sorted(Comparator.comparing(LineageDocumentSelectionParam::datasetId))
                .forEach(item -> values.add(item.datasetId() + "\0" + item.hash()));
        if (read != null) {
            return read.documentFingerprint(String.join("\n", values));
        }
        state().documents().values().stream()
                .sorted(Comparator.comparing(LineageStoredDocumentDO::id))
                .forEach(item -> values.add(item.id() + "\0" + item.hash()));
        return LineageDigestUtils.sha256(String.join("\n", values));
    }

    private LineageIssue documentIssue(LineageIssue issue, String id) {
        return new LineageIssue(
                issue.code(),
                issue.message(),
                id,
                issue.location(),
                issue.severity(),
                issue.data());
    }

    private Map<String, Object> manifest(LineageStoredDocumentDO item) {
        return result(
                APPLICATION_KEY,
                item.normalized().metadata().get(APPLICATION_KEY),
                "schema",
                item.normalized().metadata().get(IMPORT_SCHEMA_KEY),
                DATASET_ID_KEY,
                item.id(),
                "line",
                item.line(),
                "filename",
                item.filename(),
                "hash",
                item.hash(),
                "script_name",
                item.normalized().scriptName(),
                "derivations",
                item.normalized().derivations().size(),
                ISSUES_KEY,
                item.issues().size(),
                "updated_at",
                item.updatedAt().toString());
    }

    private Map<String, Object> report(
            LineageSnapshot candidate, ImportBatch batch, boolean dryRun) {
        return report(candidate, batch, dryRun, graphStats(candidate, false));
    }

    private Map<String, Object> graphStats(LineageSnapshot current, boolean raw) {
        if (raw && current.raw() != null) {
            return current.raw().stats();
        }
        if (!raw && current.mapped() != null) {
            return current.mapped().stats();
        }
        Supplier<Map<String, Object>> load =
                () ->
                        documentReads()
                                .read(
                                        current.revision(),
                                        read ->
                                                read.records(
                                                                new LineageRecordQueryDO(
                                                                        LineageRecordQueryDO.Kind
                                                                                .STATS,
                                                                        raw ? "raw" : "mapped",
                                                                        "",
                                                                        "",
                                                                        "",
                                                                        "",
                                                                        "",
                                                                        "",
                                                                        0,
                                                                        1))
                                                        .items()
                                                        .get(0)
                                                        .detail());
        var budget = publicationBudget.get();
        return budget == null ? load.get() : budget.statistics(raw, load);
    }

    private Map<String, Object> report(
            LineageSnapshot candidate,
            ImportBatch batch,
            boolean dryRun,
            Map<String, Object> stats) {
        return result(
                CHANGED_KEY,
                batch.changed(),
                UNCHANGED_KEY,
                batch.unchanged(),
                "input_count",
                batch.inputCount(),
                "dry_run",
                dryRun,
                "elapsed_millis",
                batch.elapsedMillis(),
                STATS_KEY,
                stats,
                "storage_schema_version",
                repository.schemaVersion(),
                REVISION_KEY,
                candidate.revision());
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    @Override
    public LineageDocumentsDTO documents(LineageDocumentQueryParam param) {
        String line = param.getLine();
        String application = param.getApplication();
        String q = param.getQ();
        int offset = param.offset();
        int limit = param.getFetchNum();
        return documents(line, application, q, offset, limit);
    }
}
