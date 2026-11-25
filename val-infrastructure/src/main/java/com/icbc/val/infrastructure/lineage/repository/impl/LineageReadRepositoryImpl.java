package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;
import com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException;
import com.icbc.val.domain.model.lineage.exception.LineageReadVersionException;
import com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageDocumentMatchDO;
import com.icbc.val.domain.model.lineage.query.LineageDocumentPageDO;
import com.icbc.val.domain.model.lineage.query.LineageDocumentQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNeighborDO;
import com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.domain.model.lineage.query.LineageReadPageDO;
import com.icbc.val.domain.model.lineage.query.LineageRecordPageDO;
import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.infrastructure.entity.LineageNodeMetricsEntity;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentReadConverter;
import com.icbc.val.infrastructure.lineage.converter.LineageReadConverter;
import com.icbc.val.infrastructure.mapper.LineageBusinessReadMapper;
import com.icbc.val.infrastructure.mapper.LineageDocumentReadMapper;
import com.icbc.val.infrastructure.mapper.LineageMappedReadMapper;
import com.icbc.val.infrastructure.mapper.LineageReadMapper;
import com.icbc.val.infrastructure.mapper.LineageRecordReadMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 按需读取仓储：同一事务固定发布版本，分页读取前检查载荷预算。 */
public final class LineageReadRepositoryImpl implements LineageReadRepository, com.icbc.val.domain.model.lineage.repository.LineageMappedProjectionSupport {
    private static final String UNKNOWN_NODE_MESSAGE = "Unknown lineage node: ";
    private static final String BUSINESS_LINES_KEY = "business_lines";
    private static final String DOCUMENTS_TABLE = "documents";
    private static final String ENTITIES_TABLE = "entities";
    private static final String MAPPED_VIEW = "mapped";
    private static final String MAPPING_EVIDENCE_COUNT_KEY = "mapping_evidence_count";
    private static final String PAYLOADS_TABLE = "payloads";
    private static final String QUERY_ALIASES_TABLE = "query_aliases";
    private static final String QUERY_CONTENTS_TABLE = "query_contents";
    private static final String QUERY_EDGES_TABLE = "query_edges";
    private static final String QUERY_NODES_TABLE = "query_nodes";
    private static final String QUERY_RECORDS_TABLE = "query_records";
    private static final String QUERY_STATE_TABLE = "query_state";
    private static final String RELATIONS_TABLE = "relations";
    private static final String TABLE_KEY = "table";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private final LineageReadMapper mapper;
    private final LineageMappedReadMapper mappedMapper;
    private final LineageRecordReadMapper recordMapper;
    private final LineageBusinessReadMapper businessMapper;
    private final LineageDocumentReadMapper documentMapper;
    private final LineageDocumentReadConverter documentConverter;
    private final LineageReadConverter converter;
    private final TransactionTemplate reads;
    private final boolean sqlite;
    private final String namespace;
    private final String prefix;
    private final int maxRows;
    private final long maxBytes;
    private LiveDqcLookup liveNames;
    private org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate liveJdbc;

    private LiveMappingFingerprint mappingFingerprint;
    private java.util.function.Consumer<DatabaseRevision> rebuildMappings;

    public void useCurrentMappings(DataSource source) {
        liveJdbc = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source);
        mappingFingerprint = new LiveMappingFingerprint(liveJdbc, table(QUERY_RECORDS_TABLE), table("fsis_table_mappings"), sqlite);
    }

    @Override
    public void onMappingChange(java.util.function.Consumer<DatabaseRevision> rebuild) {
        rebuildMappings = rebuild;
    }

    @Override
    public boolean mappingsChanged(DatabaseRevision expected) {
        return mappingFingerprint != null && readInternal(expected, maxRows, maxBytes,
                session -> mappingFingerprint.changed(session.revision()));
    }

    private static final class MappingChanged extends RuntimeException {
        private final DatabaseRevision revision;

        private MappingChanged(DatabaseRevision revision) {
            super("湖表映射已变更");
            this.revision = revision;
        }
    }

    public void useCurrentNames(SqlSessionTemplate sessions, String schema) {
        liveNames = new LiveDqcLookup(sessions.getMapper(com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper.class), schema, maxRows);
    }

    public LineageReadRepositoryImpl(
            DataSource source,
            SqlSessionTemplate sessions,
            PlatformTransactionManager transactions,
            String backend,
            String schema,
            String tablePrefix,
            LineageReadLimitsDO limits) {
        String normalized = Objects.requireNonNull(backend).toLowerCase(Locale.ROOT);
        validateReadLimits(normalized, limits);
        this.sqlite = "sqlite".equals(normalized);
        this.prefix = tablePrefix == null ? "" : tablePrefix;
        validateNamespace(schema);
        if (sessions.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource()
                != source) {
            throw new IllegalArgumentException("按需读取必须复用宿主数据源");
        }
        this.namespace = sqlite ? "" : '"' + schema + "\".";
        this.mapper = sessions.getMapper(LineageReadMapper.class);
        this.mappedMapper = sessions.getMapper(LineageMappedReadMapper.class);
        this.recordMapper = sessions.getMapper(LineageRecordReadMapper.class);
        this.businessMapper = sessions.getMapper(LineageBusinessReadMapper.class);
        this.documentMapper = sessions.getMapper(LineageDocumentReadMapper.class);
        this.documentConverter = new LineageDocumentReadConverter();
        this.converter = new LineageReadConverter(new ObjectMapper().findAndRegisterModules());
        this.maxRows = limits.maxRows();
        this.maxBytes = limits.maxBytes();
        this.reads = new TransactionTemplate(transactions);
        reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reads.setIsolationLevel(
                sqlite
                        ? TransactionDefinition.ISOLATION_SERIALIZABLE
                        : TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setReadOnly(true);
        reads.setTimeout(limits.timeoutSeconds());
    }

    private void validateNamespace(String schema) {
        boolean invalidPrefix = !prefix.isEmpty()
                && (!IDENTIFIER.matcher(prefix).matches() || prefix.length() > 20);
        if (invalidPrefix || (!sqlite && (schema == null || !IDENTIFIER.matcher(schema).matches()))) {
            throw new IllegalArgumentException("按需读取 schema 或表前缀无效");
        }
    }

    private static void validateReadLimits(String normalized, LineageReadLimitsDO limits) {
        if (!Set.of("sqlite", "gaussdb").contains(normalized)
                || outsideReadLimit(limits.maxRows(), 1000000)
                || outsideReadLimit(limits.maxBytes(), 1024L * 1024 * 1024)
                || outsideReadLimit(limits.timeoutSeconds(), 300)) {
            throw new IllegalArgumentException("按需读取配置无效");
        }
    }

    private static boolean outsideReadLimit(long value, long maximum) {
        return value < 1 || value > maximum;
    }

    @Override
    public <T> T read(DatabaseRevision expected, Function<ReadSession, T> query) {
        try {
            return readInternal(expected, maxRows, maxBytes, query);
        } catch (MappingChanged changed) {
            rebuildMappings.accept(changed.revision);
            return readInternal(expected, maxRows, maxBytes, query);
        }
    }

    @Override
    public <T> T readForPreparation(
            DatabaseRevision expected,
            LineagePublicationLimitsDO limits,
            Function<ReadSession, T> query) {

        Objects.requireNonNull(limits);
        var preparation = new TransactionTemplate(reads.getTransactionManager(), reads);
        preparation.setTimeout(limits.maxCalculationSeconds());
        return readInternal(
                expected,
                Math.addExact(Math.multiplyExact(limits.maxDocuments(), 4), 10000),
                Math.addExact(Math.multiplyExact(limits.maxPayloadBytes(), 4), maxBytes),
                preparation,
                query);
    }

    private <T> T readInternal(
            DatabaseRevision expected,
            int allowedRows,
            long allowedBytes,
            Function<ReadSession, T> query) {
        return readInternal(expected, allowedRows, allowedBytes, reads, query);
    }

    private <T> T readInternal(
            DatabaseRevision expected,
            int allowedRows,
            long allowedBytes,
            TransactionTemplate transaction,
            Function<ReadSession, T> query) {
        Objects.requireNonNull(query, "读取回调不能为空");
        return transaction.execute(
                status -> {
                    DatabaseRevision revision = mapper.revision(table("data_state"));
                    if (revision == null) {
                        throw new LineageStorageException("Database revision is missing");
                    }
                    if (expected != null && !expected.equals(revision)) {
                        throw new LineageReadVersionException();
                    }
                    Session session = new Session(revision, allowedRows, allowedBytes);
                    try {
                        return query.apply(session);
                    } finally {
                        session.active = false;
                    }
                });
    }

    private String table(String suffix) {
        if (!Set.of(
                        ENTITIES_TABLE,
                        RELATIONS_TABLE,
                        "derivations",
                        "data_state",
                        "issues",
                        QUERY_NODES_TABLE,
                        QUERY_EDGES_TABLE,
                        QUERY_ALIASES_TABLE,
                        QUERY_STATE_TABLE,
                        QUERY_RECORDS_TABLE,
                        QUERY_CONTENTS_TABLE,
                        "query_record_order",
                        "fsis_table_mappings",
                        DOCUMENTS_TABLE,
                        PAYLOADS_TABLE)
                .contains(suffix)) {
            throw new IllegalArgumentException("Unsupported read table");
        }
        return namespace + '"' + prefix + suffix + '"';
    }

    private final class Session implements ReadSession {
        private final DatabaseRevision revision;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private long rows;
        private long bytes;
        private boolean checkedMappings;

        private void requireCurrentMappings() {
            if (!checkedMappings && mappingFingerprint != null && rebuildMappings != null) {
                if (mappingFingerprint.changed(revision)) {
                    throw new MappingChanged(revision);
                }
                checkedMappings = true;
            }
        }

        private final int allowedRows;
        private final long allowedBytes;

        private Session(DatabaseRevision revision, int allowedRows, long allowedBytes) {
            this.revision = revision;
            this.allowedRows = allowedRows;
            this.allowedBytes = allowedBytes;
        }

        @Override
        public java.util.Map<String,Object> display(java.util.Map<String,Object> value,
                com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog fallback) {
            check();
            return liveNames == null ? fallback.decorateResult(value) : liveNames.display(value);
        }

        private void check() {
            if (!active || owner != Thread.currentThread()) {
                throw new IllegalStateException("按需读取会话已结束或跨线程使用");
            }
        }

        private void reserve(long addedRows, long addedBytes) {
            if (addedRows < 0
                    || addedBytes < 0
                    || addedRows > allowedRows - rows
                    || addedBytes > allowedBytes - bytes) {
                throw new LineageReadLimitException("本次血缘读取超过行数或载荷上限，请缩小查询范围");
            }
            rows += addedRows;
            bytes += addedBytes;
        }

        @Override
        public DatabaseRevision revision() {
            check();
            return revision;
        }

        @Override
        public LineageDocumentPageDO documents(LineageDocumentQueryDO query) {
            check();
            Objects.requireNonNull(query);
            String documents = table(DOCUMENTS_TABLE);
String payloads = table(PAYLOADS_TABLE);

            long total = documentMapper.count(documents, payloads, query, sqlite);
            long allTotal = documentMapper.allCount(documents);
            reserve(2, 16);
            var sizes = documentMapper.sizes(documents, payloads, query, sqlite);
            for (var row : sizes) {
                reserve(1, row.bytes());
            }
            var found = new HashMap<String, LineageProjectionRecordDO>();
            if (!sizes.isEmpty()) {
                for (var row :
                        documentMapper.manifests(
                                documents,
                                payloads,
                                sizes.stream().map(LineageProjectionEntity::id).toList(),
                                sqlite)) {
                    found.put(row.id(), documentConverter.manifest(row));
                }
            }
            var items = new java.util.ArrayList<LineageProjectionRecordDO>();
            for (var row : sizes) {
                if (!found.containsKey(row.id())) {
                    throw new LineageStorageException(
                            "Document changed inside its read transaction");
                }
                items.add(found.get(row.id()));
            }
            return new LineageDocumentPageDO(total, allTotal, query.offset(), items);
        }

        @Override
        public LineageProjectionRecordDO document(String id, boolean original) {
            check();
            if (id == null || id.isBlank() || id.length() > 4096) {
                throw new IllegalArgumentException("文档 ID 无效");
            }
            var size =
                    documentMapper.contentSize(
                            table(DOCUMENTS_TABLE), table(PAYLOADS_TABLE), id, original, sqlite);
            if (size == null) {
                throw new IllegalArgumentException("Unknown document: " + id);
            }
            if (size.bytes() < 0) {
                throw new LineageStorageException("Missing document payload: " + id);
            }
            reserve(1, size.bytes());
            var row = documentMapper.content(table(DOCUMENTS_TABLE), table(PAYLOADS_TABLE), id, original);
            if (row == null) {
                throw new LineageStorageException("Document changed inside its read transaction");
            }
            return documentConverter.content(row, original);
        }

        @Override
        public long legacyDocumentCount() {
            check();
            reserve(1, 8);
            return documentMapper.legacyCount(table(DOCUMENTS_TABLE), table(PAYLOADS_TABLE), sqlite);
        }

        @Override
        public List<LineageStoredDocumentDO> storedDocuments(List<String> ids) {
            check();
            if (ids == null
                    || ids.size() > 200
                    || ids.stream()
                            .anyMatch(id -> id == null || id.isBlank() || id.length() > 4096)) {
                throw new IllegalArgumentException("文档批量读取必须指定不超过 200 个有效 ID");
            }
            if (ids.isEmpty()) {
                return List.of();
            }
            return stored(
                    documentMapper.storedSizes(
                            table(DOCUMENTS_TABLE),
                            table(PAYLOADS_TABLE),
                            ids.stream().distinct().toList(),
                            sqlite));
        }

        @Override
        public List<LineageStoredDocumentDO> documentMatches(LineageDocumentMatchDO query) {
            check();
            Objects.requireNonNull(query);
            var sizes =
                    documentMapper.matchSizes(table(DOCUMENTS_TABLE), table(PAYLOADS_TABLE), query, sqlite);
            if (sizes.size() > 200) {
                throw new LineageReadLimitException("同名文档候选超过 200 份，请缩小归属或先清理重复来源");
            }
            return stored(sizes);
        }

        private List<LineageStoredDocumentDO> stored(List<LineageProjectionEntity> sizes) {
            if (sizes.isEmpty()) {
                return List.of();
            }
            if (allowedBytes > maxBytes
                    && sizes.stream().mapToLong(LineageProjectionEntity::bytes).sum() > maxBytes) {
                throw new LineageReadLimitException("单批准备载荷超过读取上限，请拆分文件或缩小同名候选范围");
            }
            for (var row : sizes) {
                if (row.bytes() < 0) {
                    throw new LineageStorageException(
                            "Missing preparation document payload: " + row.id());
                }
                reserve(1, row.bytes());
            }
            var found = new HashMap<String, LineageStoredDocumentDO>();
            for (var row :
                    documentMapper.storedRows(
                            table(DOCUMENTS_TABLE),
                            table(PAYLOADS_TABLE),
                            sizes.stream().map(LineageProjectionEntity::id).toList())) {
                found.put(row.id(), documentConverter.stored(row));
            }
            return sizes.stream()
                    .map(
                            row -> {
                                if (!found.containsKey(row.id())) {
                                    throw new LineageStorageException(
                                            "Preparation document changed inside its read transaction");
                                }
                                return found.get(row.id());
                            })
                    .sorted(java.util.Comparator.comparing(LineageStoredDocumentDO::id))
                    .toList();
        }

        @Override
        public String documentFingerprint(String prefix) {
            check();
            String selected = prefix == null ? "" : prefix;
            reserve(0, 4L * selected.length());
            var totals = documentMapper.hashTotals(table(DOCUMENTS_TABLE));
            reserve(1, 16);
            reserve(totals.rows(), totals.bytes());
            var hashes = documentMapper.hashes(table(DOCUMENTS_TABLE), allowedRows);
            if (hashes.size() != totals.rows()) {
                throw new LineageStorageException(
                        "Document identities changed inside their read transaction");
            }
            return documentConverter.fingerprint(hashes, selected);
        }

        @Override
        public ReadSession mapped() {
            requireProjection();
            return new MappedSession(this);
        }

        private void requireProjection() {
            check();
            try {
                Integer format = mappedMapper.formatVersion(table(QUERY_STATE_TABLE));
                if (!Integer.valueOf(5).equals(format)
                        || !revision.equals(mapper.revision(table(QUERY_STATE_TABLE)))) {
                    throw new LineageReadProjectionException();
                }
            } catch (org.springframework.dao.DataAccessException missingLayout) {
                Throwable cause = missingLayout;
                while (cause.getCause() != null) {
                    cause = cause.getCause();
                }
                if (!missingProjectionLayout(cause)) {
                    throw missingLayout;
                }
                // 固定的版本标记查询也用于识别可选查询扩展是否缺失或准备不完整。
                var failure = new LineageReadProjectionException();
                failure.initCause(missingLayout);
                throw failure;
            }
        }

        private boolean missingProjectionLayout(Throwable cause) {
            if (!(cause instanceof java.sql.SQLException sql)) {
                return false;
            }
            if ("42P01".equals(sql.getSQLState()) || "42703".equals(sql.getSQLState())) {
                return true;
            }
            return sqlite && sql.getErrorCode() == 1
                    && (String.valueOf(sql.getMessage()).contains("no such table")
                            || String.valueOf(sql.getMessage()).contains("no such column"));
        }

        @Override
        public LineageRecordPageDO records(LineageRecordQueryDO query) {
            return records(query, null, "DIRECT");
        }

        private LineageRecordPageDO records(
                LineageRecordQueryDO query, LineageBusinessQueryDO business, String evidenceMode) {
            requireProjection();
            if (MAPPED_VIEW.equals(query.view())) {
                requireCurrentMappings();
            }
            var selected = resolveRecordQuery(query);
            String name = table(QUERY_RECORDS_TABLE);
            var metrics = recordMapper.metrics(name, selected, business, evidenceMode);
            reserve(1, 40);
            var statusCounts = new java.util.TreeMap<String, Long>();
            if (query.kind() == LineageRecordQueryDO.Kind.BUSINESS_DIAGNOSTIC) {
                for (var row : recordMapper.statusCounts(name, selected)) {
                    String code = row.code() == null ? "" : row.code();
                    reserve(1, 4L * code.length() + 16);
                    statusCounts.put(code, row.count());
                }
            }
            var sizes =
                    recordMapper.sizes(
                            name,
                            table(QUERY_CONTENTS_TABLE),
                            table("query_record_order"),
                            selected,
                            sqlite,
                            business,
                            evidenceMode);
            for (var row : sizes) {
                reserve(1, row.bytes());
            }
            var items = new java.util.ArrayList<LineageProjectionRecordDO>();
            if (!sizes.isEmpty()) {
                var found = new HashMap<String, LineageProjectionRecordDO>();
                recordMapper
                        .details(
                                name,
                                table(QUERY_CONTENTS_TABLE),
                                sizes.stream().map(LineageProjectionEntity::id).toList())
                        .stream()
                        .map(converter::queryRecord)
                        .forEach(row -> found.put(row.id(), row));
                for (var row : sizes) {
                    if (!found.containsKey(row.id())) {
                        throw new LineageStorageException(
                                "Query record changed inside its read transaction");
                    }
                    items.add(found.get(row.id()));
                }
            }
            return new LineageRecordPageDO(
                    metrics.total(),
                    metrics.unfiltered(),
                    metrics.upstream(),
                    metrics.downstream(),
                    metrics.internal(),
                    query.offset(),
                    items,
                    statusCounts);
        }

        private LineageRecordQueryDO resolveRecordQuery(LineageRecordQueryDO query) {
                        String root = query.root();
            String source = query.source();
            String target = query.target();

                        if (!root.isEmpty()) {
                            if (MAPPED_VIEW.equals(query.view())) {
                                var view = new MappedSession(this);
                                root = view.resolve(root);
                                if (!source.isEmpty()) {
                                    source = view.resolve(source);
                                }
                                if (!target.isEmpty()) {
                                    target = view.resolve(target);
                                }
                            } else {
                                var scope =
                                        new LineageProjectionQueryDO(
                                                LineageProjectionQueryDO.Kind.NODE,
                                                List.of(root),
                                                null,
                                                null,
                                                null,
                                                0,
                                                1);
                                if (projections(scope).items().isEmpty()) {
                                    throw new IllegalArgumentException(UNKNOWN_NODE_MESSAGE + root);
                                }
                            }
                        }
                        return new LineageRecordQueryDO(
                                        query.kind(),
                                        query.view(),
                                        root,
                                        source,
                                        target,
                                        query.text(),
                                        query.code(),
                                        query.severity(),
                                        query.offset(),
                                        query.limit());
        }

        @Override
        public ReadSession business(LineageBusinessQueryDO query) {
            requireProjection();
            return new BusinessSession(this, query);
        }

        @Override
        public List<LineageProjectionRecordDO> nodes(List<String> ids) {
            var query =
                    new LineageProjectionQueryDO(
                            LineageProjectionQueryDO.Kind.NODE, ids, null, null, null, 0, 200);
            if (query.ids().isEmpty()) {
                throw new IllegalArgumentException("节点读取必须指定 ID");
            }
            var records = projections(query).items();
            var metrics = new HashMap<String, LineageNodeMetricsEntity>();
            for (String level : List.of(TABLE_KEY, "column")) {
                var selected =
                        records.stream()
                                .filter(
                                        row ->
                                                TABLE_KEY.equals(level)
                                                        == TABLE_KEY.equals(row.detail().get("type")))
                                .map(LineageProjectionRecordDO::id)
                                .toList();
                if (selected.isEmpty()) {
                    continue;
                }
                var scope = new LineageNeighborQueryDO(selected, level, "both", true, true, 0, 200);
                for (var metric :
                        mapper.nodeMetrics(
                                table(ENTITIES_TABLE),
                                table(RELATIONS_TABLE),
                                table("issues"),
                                scope,
                                sqlite)) {
                    reserve(1, 4L * metric.id().length() + 48);
                    metrics.put(metric.id(), metric);
                }
            }
            return records.stream()
                    .map(
                            row -> {
                                var metric = metrics.get(row.id());
                                if (metric == null) {
                                    throw new LineageStorageException("Node metrics are missing");
                                }
                                return converter.node(row, metric);
                            })
                    .toList();
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query) {
            return search(query, "");
        }

        private LineageReadPageDO<LineageProjectionRecordDO> search(
                LineageNodeSearchDO query, String tag) {
            check();
            if (liveNames != null) {
                query = new LineageNodeSearchDO(query.text(), query.kind(), query.namespace(), query.schema(), query.status(),
                        query.parentId(), query.line(), query.application(), query.name(), query.selectedId(), liveNames.search(query), query.offset(), query.limit());
            }
            long total =
                    mapper.nodeSearchCount(
                            table(ENTITIES_TABLE), query, sqlite, table(QUERY_RECORDS_TABLE), tag);
            var selected =
                    mapper.nodeSearchSizes(
                            table(ENTITIES_TABLE), query, sqlite, table(QUERY_RECORDS_TABLE), tag);
            // 此处只读取标识；节点详情和指标的读取预算由 nodes() 统一管理。
            for (var row : selected) {
                reserve(1, 4L * row.id().length());
            }
            if (selected.isEmpty()) {
                return new LineageReadPageDO<>(total, query.offset(), List.of());
            }
            var byId = new HashMap<String, LineageProjectionRecordDO>();
            nodes(selected.stream().map(LineageProjectionEntity::id).toList())
                    .forEach(row -> byId.put(row.id(), row));
            return new LineageReadPageDO<>(
                    total,
                    query.offset(),
                    selected.stream()
                            .map(
                                    row -> {
                                        var node = byId.get(row.id());
                                        if (node == null) {
                                            throw new LineageStorageException(
                                                    "Search changed inside its read transaction");
                                        }
                                        return node;
                                    })
                            .toList());
        }

        @Override
        public long relatedFieldCount(String tableId) {
            check();
            if (tableId == null || !tableId.startsWith("table:") || tableId.length() > 4096) {
                throw new IllegalArgumentException("需要指定数据表");
            }
            reserve(1, 8);
            return mapper.relatedFieldCount(table(ENTITIES_TABLE), table(RELATIONS_TABLE), tableId);
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> projections(
                LineageProjectionQueryDO query) {
            check();
            String name =
                    table(
                            switch (query.kind()) {
                                case NODE -> ENTITIES_TABLE;
                                case DEFINITION -> "derivations";
                                case RELATION -> RELATIONS_TABLE;
                            });
            long total = mapper.projectionCount(name, query);
            List<LineageProjectionEntity> sizes = mapper.projectionSizes(name, query, sqlite);
            for (LineageProjectionEntity row : sizes) {
                reserve(1, row.bytes());
            }
            if (sizes.isEmpty()) {
                return new LineageReadPageDO<>(total, query.offset(), List.of());
            }
            List<String> ids = sizes.stream().map(LineageProjectionEntity::id).toList();
            var details = mapper.projectionDetails(name, ids);
            if (!ids.equals(details.stream().map(LineageProjectionEntity::id).toList())) {
                throw new LineageStorageException("Projection changed inside its read transaction");
            }
            return new LineageReadPageDO<>(
                    total, query.offset(), details.stream().map(converter::projection).toList());
        }

        @Override
        public LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query) {
            check();
            long total = mapper.neighborCount(table(ENTITIES_TABLE), table(RELATIONS_TABLE), query, sqlite);
            var items = mapper.neighbors(table(ENTITIES_TABLE), table(RELATIONS_TABLE), query, sqlite);
            for (var row : items) {
                reserve(1, 4L * (row.source().length() + row.target().length()) + 32);
            }
            return new LineageReadPageDO<>(
                    total, query.offset(), items.stream().map(converter::neighbor).toList());
        }
    }

    /** 业务查询适配器复用基础读取会话，不构建常驻内存的完整图。 */
    private final class BusinessSession implements ReadSession {
        private final Session owner;
        private final ReadSession base;
        private final LineageBusinessQueryDO context;
        private final java.util.Map<String, Object> summary;
        private final java.util.Map<String, Object> plan;
        private final List<String> constrained;
        private final java.util.Map<String, java.util.Map<String, Object>> edges = new HashMap<>();

        @Override
        public java.util.Map<String,Object> display(java.util.Map<String,Object> value,
                com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog fallback) {
            return owner.display(value, fallback);
        }

        private BusinessSession(Session owner, LineageBusinessQueryDO requested) {
            this.owner = owner;
            this.base = MAPPED_VIEW.equals(requested.view()) ? new MappedSession(owner) : owner;
            String root = requested.root().isEmpty() ? "" : base.resolve(requested.root());
            validateRawRoot(requested, root);
            context =
                    new LineageBusinessQueryDO(
                            requested.view(),
                            root,
                            requested.tag(),
                            requested.purpose(),
                            requested.scopeMode(),
                            requested.direction());
            summary = businessSummary(root);
            boolean proof = needsProof(root);
            plan =
                    proof
                            ? header(LineageRecordQueryDO.Kind.BUSINESS_PLAN, root)
                            : java.util.Map.of();
            if (proof
                    && plan.isEmpty()
                    && context.purpose() == LineageBusinessQueryDO.Purpose.FIELD) {
                throw new LineageStorageException("Published business proof is missing");
            }
            constrained = constrainedTargets();
        }

        private List<String> constrainedTargets() {
            if ("applied".equals(plan.get("status"))) {
                @SuppressWarnings("unchecked")
                var targets = (List<String>) plan.get("constrained_targets");
                if (targets == null || targets.size() > 200) {
                    throw new LineageReadLimitException("业务证明范围超过读取上限");
                }
                return List.copyOf(targets);
            }
            return List.of();
        }

        private boolean needsProof(String root) {
            if (!"proven".equals(context.scopeMode()) || !root.startsWith("column:")) {
                return false;
            }
            return context.purpose() == LineageBusinessQueryDO.Purpose.EVIDENCE
                    || (context.purpose() == LineageBusinessQueryDO.Purpose.FIELD
                            && !"downstream".equals(context.direction()));
        }

        private java.util.Map<String, Object> businessSummary(String root) {
            if (context.purpose() == LineageBusinessQueryDO.Purpose.FIELD
                    && !root.startsWith("column:")) {
                throw new IllegalArgumentException(
                        "Select a column before querying business lineage");
            }
            String summaryRoot =
                    context.purpose() == LineageBusinessQueryDO.Purpose.FIELD ? root : "";
            var value = header(LineageRecordQueryDO.Kind.BUSINESS_SUMMARY, summaryRoot);
            if (value.isEmpty() && context.purpose() != LineageBusinessQueryDO.Purpose.EVIDENCE) {
                throw new IllegalArgumentException(
                        context.purpose() == LineageBusinessQueryDO.Purpose.FIELD
                                ? "The selected column has no record for this business label"
                                : "Unknown business tag: " + context.tag());
            }
            return value;
        }

        private void validateRawRoot(LineageBusinessQueryDO requested, String root) {
            if (!root.isEmpty()
                    && "raw".equals(requested.view())
                    && owner.projections(
                                    new LineageProjectionQueryDO(
                                            LineageProjectionQueryDO.Kind.NODE,
                                            List.of(root),
                                            null,
                                            null,
                                            null,
                                            0,
                                            1))
                            .items()
                            .isEmpty()) {
                throw new IllegalArgumentException(UNKNOWN_NODE_MESSAGE + root);
            }
        }

        private java.util.Map<String, Object> header(LineageRecordQueryDO.Kind kind, String root) {
            var page =
                    owner.records(
                            new LineageRecordQueryDO(
                                    kind,
                                    context.view(),
                                    root,
                                    "",
                                    "",
                                    "",
                                    context.tag(),
                                    "",
                                    0,
                                    1));
            if (page.total() > 1) {
                throw new LineageStorageException("Published business header is ambiguous");
            }
            return page.items().isEmpty() ? java.util.Map.of() : page.items().get(0).detail();
        }

        @Override
        public DatabaseRevision revision() {
            return owner.revision();
        }

        @Override
        public String resolve(String id) {
            owner.check();
            return base.resolve(id);
        }

        @Override
        public ReadSession mapped() {
            return owner.mapped();
        }

        @Override
        public ReadSession business(LineageBusinessQueryDO query) {
            return owner.business(query);
        }

        @Override
        public java.util.Map<String, Object> businessSummary() {
            owner.check();
            return new java.util.LinkedHashMap<>(summary);
        }

        @Override
        public java.util.Map<String, Object> businessPlan() {
            owner.check();
            return new java.util.LinkedHashMap<>(plan);
        }

        @Override
        public LineageRecordPageDO records(LineageRecordQueryDO query) {
            owner.check();
            if (!query.view().equals(context.view())) {
                throw new IllegalArgumentException("业务查询视图不一致");
            }
            return owner.records(
                    query,
                    query.kind() == LineageRecordQueryDO.Kind.EVIDENCE ? context : null,
                    constrained.isEmpty() ? "DIRECT" : "PROVEN");
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query) {
            owner.check();
            if (!query.name().isEmpty()) {
                throw new IllegalArgumentException("业务标签搜索请使用节点搜索条件");
            }
            return base instanceof MappedSession mapped
                    ? mapped.search(query, context.tag())
                    : owner.search(query, context.tag());
        }

        @Override
        public long relatedFieldCount(String id) {
            owner.check();
            return base.relatedFieldCount(id);
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> projections(
                LineageProjectionQueryDO query) {
            owner.check();
            return base.projections(query);
        }

        @Override
        public List<LineageProjectionRecordDO> nodes(List<String> ids) {
            owner.check();
            var nodes = base.nodes(ids);
            var info = new HashMap<String, java.util.Map<String, Object>>();
            if (context.purpose() == LineageBusinessQueryDO.Purpose.ANNOTATION
                    && !nodes.isEmpty()) {
                var sizes =
                        businessMapper.nodeSizes(
                                table(QUERY_RECORDS_TABLE),
                                context,
                                nodes.stream().map(LineageProjectionRecordDO::id).toList(),
                                sqlite);
                if (sizes.size() > nodes.size()) {
                    throw new LineageStorageException(
                            "Published business node metrics are ambiguous");
                }
                for (var row : sizes) {
                    owner.reserve(1, row.bytes());
                }
                if (!sizes.isEmpty()) {
                    for (var row :
                            mapper.projectionDetails(
                                    table(QUERY_RECORDS_TABLE),
                                    sizes.stream().map(LineageProjectionEntity::id).toList())) {
                        var detail = converter.projection(row).detail();
                        info.put((String) detail.get("id"), detail);
                    }
                }
            }
            return nodes.stream()
                    .map(
                            row -> {
                                var value = new java.util.LinkedHashMap<>(row.detail());
                                if (context.purpose() == LineageBusinessQueryDO.Purpose.FIELD) {
                                    value.put("business_match", row.id().equals(context.root()));
                                } else if (context.purpose()
                                        == LineageBusinessQueryDO.Purpose.ANNOTATION) {
                                    value.putAll(
                                            info.getOrDefault(
                                                    row.id(),
                                                    java.util.Map.of(
                                                            "business_match",
                                                            false,
                                                            "business_field_count",
                                                            0,
                                                            "business_branch_count",
                                                            0,
                                                            "business_evidence_count",
                                                            0)));
                                }
                                return new LineageProjectionRecordDO(row.id(), value);
                            })
                    .toList();
        }

        @Override
        public LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query) {
            owner.check();
            long total =
                    businessMapper.count(
                            table(QUERY_RECORDS_TABLE), query, context, constrained, sqlite);
            var selected =
                    businessMapper.edges(
                            table(QUERY_RECORDS_TABLE), query, context, constrained, sqlite);
            for (var row : selected) {
                owner.reserve(
                        1, row.bytes() + 4L * (row.source().length() + row.target().length()) + 96);
            }
            var pairs =
                    selected.stream()
                            .map(
                                    row ->
                                            new LineageNeighborDO(
                                                    row.source(), row.target(), row.evidence()))
                            .toList();
            var lines = businessEdgeLines(query, pairs);
            for (var row : selected) {
                java.util.Map<String, Object> value = new java.util.LinkedHashMap<>();
                if (context.purpose() == LineageBusinessQueryDO.Purpose.FIELD) {
                    long direct = directEvidence(row);
                    value.put("business_match_count", direct);
                    value.put("business_direct_count", direct);
                    value.put("business_inherited_count", 0);
                    value.put(
                            "business_path_count",
                            row.scoped() && !row.target().equals(context.root())
                                    ? row.selected()
                                    : 0);
                    value.put("business_evidence_scoped", row.scoped());
                    if (row.scoped()) {
                        value.put("evidence_count", row.selected());
                    }
                } else {
                    value.put("business_match_count", row.matched());
                    value.put("business_direct_count", row.matched());
                    value.put("business_inherited_count", 0);
                }
                if (MAPPED_VIEW.equals(context.view())) {
                    value.put(
                            MAPPING_EVIDENCE_COUNT_KEY,
                            row.scoped() ? row.selectedMapped() : row.mapped());
                    var businessLines = lines.get(row.source() + "\0" + row.target());
                    if (businessLines == null) {
                        throw new LineageStorageException("Mapped business edge lines are missing");
                    }
                    value.put(BUSINESS_LINES_KEY, businessLines);
                }
                edges.put(query.level() + "\0" + row.source() + "\0" + row.target(), value);
            }
            return new LineageReadPageDO<>(total, query.offset(), pairs);
        }

        private long directEvidence(com.icbc.val.infrastructure.entity.LineageBusinessEdgeEntity row) {
            if (!row.target().equals(context.root())) {
                return 0;
            }
            return row.scoped() ? row.selected() : row.direct();
        }

        private java.util.Map<String, List<String>> businessEdgeLines(
                LineageNeighborQueryDO query,
                List<LineageNeighborDO> pairs) {
            var lines = new HashMap<String, List<String>>();
            if (MAPPED_VIEW.equals(context.view())) {
                for (int offset = 0; offset < pairs.size(); offset += 200) {
                    var batch = pairs.subList(offset, Math.min(offset + 200, pairs.size()));
                    for (var row :
                            businessMapper.lines(
                                    table(QUERY_RECORDS_TABLE),
                                    query,
                                    context,
                                    constrained,
                                    batch,
                                    sqlite)) {
                        lines.put(row.source() + "\0" + row.target(), converter.edgeLines(row));
                    }
                }
            }
            return lines;
        }

        @Override
        public java.util.Map<String, Object> edgeMetadata(
                String level, String source, String target) {
            owner.check();
            var value = edges.get(level + "\0" + source + "\0" + target);
            if (value == null) {
                throw new IllegalStateException("Missing traversed business edge");
            }
            return value;
        }
    }

    /** 原始视图和映射视图处于同一回调，共用事务和读取预算。 */
    private final class MappedSession implements ReadSession {
        private final Session owner;
        private final java.util.Map<String, String> aliases = new HashMap<>();
        private final java.util.Map<String, java.util.Map<String, Object>> edges = new HashMap<>();

        @Override
        public java.util.Map<String,Object> display(java.util.Map<String,Object> value,
                com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog fallback) {
            return owner.display(value, fallback);
        }

        private final LiveTableMappings mappings;
        private final LiveMappedEdges topology;
        private final LiveMappedNodes members;

        private MappedSession(Session owner) {
            this.owner = owner;
            mappings = new LiveTableMappings(liveJdbc, LineageReadRepositoryImpl.this::table, maxRows);
            topology = new LiveMappedEdges(mappings, liveJdbc, LineageReadRepositoryImpl.this::table, sqlite, maxRows);
            members = new LiveMappedNodes(liveJdbc, mappings, topology, LineageReadRepositoryImpl.this::table, maxRows);
        }

        @Override
        public DatabaseRevision revision() {
            return owner.revision();
        }

        @Override
        public ReadSession mapped() {
            owner.check();
            return this;
        }

        @Override
        public LineageRecordPageDO records(LineageRecordQueryDO query) {
            return owner.records(query);
        }

        @Override
        public ReadSession business(LineageBusinessQueryDO query) {
            return owner.business(query);
        }

        @Override
        public String resolve(String id) {
            owner.check();
            new LineageProjectionQueryDO(
                    LineageProjectionQueryDO.Kind.NODE, List.of(id), null, null, null, 0, 1);
            String resolved = aliases.get(id);
            if (resolved == null) {
                if (liveJdbc == null) {
                    resolved = mappedMapper.resolve(table(QUERY_ALIASES_TABLE), id);
                } else {
                    mappings.prepare(List.of(id));
                    String target = mappings.canonical(id);
                    var sources = mappings.physical(List.of(target));
                    if (sources.contains(id) || (id.equals(target) && !sources.isEmpty())) {
                        resolved = target;
                    }
                }
                owner.reserve(1, 4L * (id.length() + (resolved == null ? 0 : resolved.length())));
                if (resolved == null) {
                    throw new IllegalArgumentException(UNKNOWN_NODE_MESSAGE + id);
                }
                aliases.put(id, resolved);
                aliases.put(resolved, resolved);
            }
            return resolved;
        }

        private List<LineageProjectionRecordDO> details(
                String name, List<LineageProjectionEntity> sizes) {
            for (var row : sizes) {
                owner.reserve(1, row.bytes());
            }
            if (sizes.isEmpty()) {
                return List.of();
            }
            var selected = sizes.stream().map(LineageProjectionEntity::id).toList();
            var found = new HashMap<String, LineageProjectionRecordDO>();
            mapper.projectionDetails(name, selected).stream()
                    .map(converter::projection)
                    .forEach(row -> found.put(row.id(), row));
            if (found.size() != selected.size() || !found.keySet().containsAll(selected)) {
                throw new LineageStorageException(
                        "Mapped projection changed inside its read transaction");
            }
            return selected.stream().map(found::get).toList();
        }

        @Override
        public List<LineageProjectionRecordDO> nodes(List<String> ids) {
            var query =
                    new LineageProjectionQueryDO(
                            LineageProjectionQueryDO.Kind.NODE, ids, null, null, null, 0, 200);
            if (query.ids().isEmpty()) {
                throw new IllegalArgumentException("节点读取必须指定 ID");
            }
            owner.requireCurrentMappings();
            var rows = projections(query).items();
            if (liveJdbc != null && !owner.checkedMappings) {
                rows = members.nodes(query.ids(), rows);
            }
            rows.forEach(row -> aliases.put(row.id(), row.id()));
            return rows;
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> projections(
                LineageProjectionQueryDO query) {
            owner.check();
            if (query.kind() != LineageProjectionQueryDO.Kind.NODE) {
                throw new IllegalArgumentException("映射依据请使用依据查询入口");
            }
            String name = table(QUERY_NODES_TABLE);
            return new LineageReadPageDO<>(
                    mapper.projectionCount(name, query),
                    query.offset(),
                    details(name, mapper.projectionSizes(name, query, sqlite)));
        }

        @Override
        public LineageReadPageDO<LineageProjectionRecordDO> search(LineageNodeSearchDO query) {
            return search(query, "");
        }

        private LineageReadPageDO<LineageProjectionRecordDO> search(
                LineageNodeSearchDO query, String tag) {
            owner.check();
            if (liveJdbc != null) {
                var search = new LiveMappedSearch(liveJdbc, LineageReadRepositoryImpl.this::table, sqlite);
                String parent = query.parentId().isEmpty() ? "" : resolve(query.parentId());
                var names = liveNames == null ? query.names() : liveNames.search(query);
                var page = search.search(query, parent, tag, names);
                return new LineageReadPageDO<>(page.total(), page.offset(), page.items().isEmpty() ? List.of() : nodes(page.items()));
            }
            boolean asset = TABLE_KEY.equals(query.kind()) && !query.name().isEmpty();
            var selected =
                    new LineageNodeSearchDO(
                            query.text(),
                            query.kind(),
                            query.namespace(),
                            query.schema(),
                            query.status(),
                            query.parentId().isEmpty() ? "" : resolve(query.parentId()),
                            query.line(),
                            query.application(),
                            query.name(),
                            asset ? "" : query.selectedId(),
                            List.of(),
                            query.offset(),
                            query.limit());
            String name = table(QUERY_NODES_TABLE);
            if (asset) {
                return new LineageReadPageDO<>(
                        mappedMapper.assetCount(
                                name,
                                table(ENTITIES_TABLE),
                                table(QUERY_ALIASES_TABLE),
                                selected,
                                query.selectedId(),
                                sqlite),
                        selected.offset(),
                        details(
                                name,
                                mappedMapper.assetSizes(
                                        name,
                                        table(ENTITIES_TABLE),
                                        table(QUERY_ALIASES_TABLE),
                                        selected,
                                        query.selectedId(),
                                        sqlite)));
            }
            return new LineageReadPageDO<>(
                    mappedMapper.searchCount(name, selected, sqlite, table(QUERY_RECORDS_TABLE), tag),
                    selected.offset(),
                    details(
                            name,
                            mappedMapper.searchSizes(
                                    name, selected, sqlite, table(QUERY_RECORDS_TABLE), tag)));
        }

        @Override
        public long relatedFieldCount(String tableId) {
            owner.check();
            String canonical = resolve(tableId);
            if (!canonical.startsWith("table:")) {
                throw new IllegalArgumentException("需要指定数据表");
            }
            owner.reserve(1, 8);
            if (liveJdbc != null) {
                return new LiveMappedSearch(liveJdbc, LineageReadRepositoryImpl.this::table, sqlite).relatedFields(canonical);
            }
            return mapper.relatedFieldCount(table(QUERY_NODES_TABLE), table(QUERY_EDGES_TABLE), canonical);
        }

        @Override
        public LineageReadPageDO<LineageNeighborDO> neighbors(LineageNeighborQueryDO query) {
            owner.check();
            if (liveJdbc != null) {
                var page = topology.read(query);
                owner.reserve(page.items().size(), page.items().stream().mapToLong(row -> 4L * (row.source().length() + row.target().length()) + 32).sum());
                return page;
            }
            long total = mappedMapper.neighborCount(table(QUERY_EDGES_TABLE), query);
            var records =
                    details(
                            table(QUERY_EDGES_TABLE),
                            mappedMapper.neighborSizes(table(QUERY_EDGES_TABLE), query, sqlite));
            return new LineageReadPageDO<>(
                    total,
                    query.offset(),
                    records.stream()
                            .map(
                                    row -> {
                                        var value = row.detail();
                                        String source = (String) value.get("source");
String target = (String) value.get("target");

                                        aliases.put(source, source);
                                        aliases.put(target, target);
                                        edges.put(
                                                query.level() + "\0" + source + "\0" + target,
                                                java.util.Map.of(
                                                        MAPPING_EVIDENCE_COUNT_KEY,
                                                        value.get(MAPPING_EVIDENCE_COUNT_KEY),
                                                        BUSINESS_LINES_KEY,
                                                        value.get(BUSINESS_LINES_KEY)));
                                        return new LineageNeighborDO(
                                                source,
                                                target,
                                                ((Number) value.get("evidence_count")).longValue());
                                    })
                            .toList());
        }

        @Override
        public java.util.Map<String, Object> edgeMetadata(
                String level, String source, String target) {
            owner.check();
            var value = liveJdbc == null ? edges.get(level + "\0" + source + "\0" + target) : topology.metadata(source, target);
            if (value == null) {
                throw new IllegalStateException("Missing traversed mapped edge");
            }
            return value;
        }
    }
}
