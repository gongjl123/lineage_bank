package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import com.icbc.val.infrastructure.mapper.LineageHistoryMapper;
import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;
import com.icbc.val.domain.model.lineage.LineageDocumentIdentityDO;
import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;
import com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportProgress;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineagePublicationInputDO;
import com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO;
import com.icbc.val.domain.model.lineage.LineagePublicationSizeDO;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.domain.model.lineage.exception.LineageReadVersionException;
import com.icbc.val.domain.model.lineage.exception.WriterBusyException;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.infrastructure.mapper.LineageDocumentReadMapper;
import com.icbc.val.infrastructure.mapper.LineageImportMapper;
import com.icbc.val.infrastructure.mapper.LineageStorageMapper;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.icbc.val.infrastructure.entity.*;

/** Spring 事务仓储；Mapper 读取与有界 JDBC 批写共享同一事务连接。 */
public final class LineageRepositoryImpl implements LineageRepository {
    private static final java.util.Set<String> STOPPED_SERVER_STATES = java.util.Set.of("57P01", "57P02", "57P03");
    private static final String CATALOG_RELEASES_TABLE = "catalog_releases";
    private static final String DATA_STATE_TABLE = "data_state";
    private static final String DERIVATIONS_TABLE = "derivations";
    private static final String DOCUMENTS_TABLE = "documents";
    private static final String ENTITIES_TABLE = "entities";
    private static final String FINGERPRINT_KEY = "fingerprint";
    private static final String FSIS_TABLE_MAPPINGS_TABLE = "fsis_table_mappings";
    private static final String INSERT_INTO_SQL = "INSERT INTO ";
    private static final String ISSUES_TABLE = "issues";
    private static final String OPERATION_PUBLICATIONS_TABLE = "operation_publications";
    private static final String PAYLOADS_TABLE = "payloads";
    private static final String PHASE_WRITING = "writing";
    private static final String RELATIONS_TABLE = "relations";
    private static final String SELECT_SHARED_RECORD_SQL = "SELECT id,version,payload,updated_at,expires_at FROM ";
    private static final String SHARED_RECORDS_TABLE = "shared_records";
    private static final String UPDATE_SQL = "UPDATE ";
    private static final String WRITE_COORDINATION_TABLE = "write_coordination";

    private static final String GAUSSDB = "gaussdb";
    private static final String SQLITE = "sqlite";


    private static final Logger LOG = LoggerFactory.getLogger(LineageRepositoryImpl.class);
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final TypeReference<List<LineageIssue>> ISSUES = new TypeReference<>() {};

    private final DataSource dataSource;
    private final DataSource transactionalSource;
    private final LineageStorageMapper mapper;
    private final LineageImportMapper importMapper;
    private final LineageDocumentReadMapper documentMapper;
    private final com.icbc.val.domain.model.lineage.repository.LineageFileRepository fileContents;
    private final TransactionTemplate writeTransactions;
    private final TransactionTemplate snapshotTransactions;
    private final ObjectMapper json;
    private final ImportHistoryWriter historyWriter;
    private final ImportHistoryReader history;
    private final String backend;
    private final String schema;
    private final String prefix;
    private final String tablePrefix;
    private final boolean ownsDataSource;
    private final int coordinationQuerySeconds;
    private final int coordinationNetworkMillis;

    public LineageRepositoryImpl(
            DataSource dataSource,
            SqlSessionTemplate sessions,
            PlatformTransactionManager transactions,
            LineageStorageSettings settings,
            boolean ownsDataSource,
            int coordinationQuerySeconds,
            int coordinationNetworkMillis) {
        validateCoordinationTimeouts(coordinationQuerySeconds, coordinationNetworkMillis);
        this.coordinationQuerySeconds = coordinationQuerySeconds;
        this.coordinationNetworkMillis = coordinationNetworkMillis;
        this.dataSource = dataSource;
        this.transactionalSource = new TransactionAwareDataSourceProxy(dataSource);
        if (sessions.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource()
                != dataSource) {
            throw new IllegalArgumentException("Lineage Mapper must use primaryDataSource");
        }
        this.mapper = sessions.getMapper(LineageStorageMapper.class);
        this.importMapper = sessions.getMapper(LineageImportMapper.class);
        this.documentMapper = sessions.getMapper(LineageDocumentReadMapper.class);
        this.writeTransactions = transactionTemplate(transactions);
        this.snapshotTransactions = transactionTemplate(transactions);
        this.snapshotTransactions.setIsolationLevel(
                SQLITE.equalsIgnoreCase(settings.backend())
                        ? TransactionDefinition.ISOLATION_SERIALIZABLE
                        : TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.backend = normalizeBackend(settings.backend());
        this.schema = checkedSchema(this.backend, settings.schema());
        this.prefix = GAUSSDB.equals(this.backend) ? quote(this.schema) + "." : "";
        this.tablePrefix = settings.tablePrefix() == null ? "" : settings.tablePrefix();
        if (!this.tablePrefix.isEmpty()
                && (!IDENTIFIER.matcher(this.tablePrefix).matches()
                        || this.tablePrefix.length() > 20)) {
            throw new IllegalArgumentException("Invalid lineage table prefix");
        }
        this.ownsDataSource = ownsDataSource;
        this.json = settings.json();
        var historyTables = new LineageImportHistoryTables(this::table);
        this.history = new ImportHistoryReader(sessions.getMapper(LineageHistoryMapper.class), historyTables, json);
        this.historyWriter = new ImportHistoryWriter(json, historyTables, sessions, coordinationQuerySeconds);
        this.fileContents =
                new LineageFileRepositoryImpl(
                        sessions, table("upload_contents"), table(SHARED_RECORDS_TABLE));
        if (schemaVersion() != SCHEMA_VERSION) {
            throw new LineageStorageException(
                    "Storage migration is required before starting this instance");
        }
        revision();
        sharedRecords("jobs", true, 1);
    }

    private static String checkedSchema(String backend, String schema) {
        String normalized =
                schema == null || schema.isBlank()
                        ? "lineage"
                        : schema;
        if (GAUSSDB.equals(backend) && !IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Invalid GaussDB schema name");
        }
        return normalized;
    }

    private static void validateCoordinationTimeouts(
            int coordinationQuerySeconds,
            int coordinationNetworkMillis) {
        if (coordinationQuerySeconds < 1
                || coordinationQuerySeconds > 60
                || coordinationNetworkMillis < 1000
                || coordinationNetworkMillis > 120000) {
            throw new IllegalArgumentException("Invalid coordination timeout limits");
        }
    }

    public com.icbc.val.domain.model.lineage.repository.LineageImportHistory importHistory() {
        return history;
    }

    @Override
    public String backend() {
        return backend;
    }

    @Override
    public com.icbc.val.domain.model.lineage.repository.LineageFileRepository fileContents() {
        return fileContents;
    }

    @Override
    public int schemaVersion() {
        try (CoordinationJdbcScope scope = coordination();
                Statement statement = shortQuery(scope.connection());
                ResultSet rows =
                        statement.executeQuery("SELECT version FROM " + table("schema_version"))) {
            if (!rows.next()) {
                throw new LineageStorageException("Storage schema version is missing");
            }
            int version = rows.getInt(1);
            if (rows.next()) {
                throw new LineageStorageException("Storage contains multiple schema versions");
            }
            return version;
        } catch (SQLException exception) {
            throw failure("Cannot read storage schema version", exception);
        }
    }

    @Override
    public List<LineageStoredDocumentDO> loadDocuments() {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return loadDocumentsOnce();
            } catch (LineageStorageException exception) {
                if (attempt == 1 || !retryableConnectionFailure(exception)) {
                    throw exception;
                }
            }
        }
        throw new LineageStorageException(
                "Cannot load lineage documents after one connection retry");
    }

    private List<LineageStoredDocumentDO> loadDocumentsOnce() {
        return transact(
                writeTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        return readStoredDocuments(Map.of());
                    } catch (SQLException | java.io.IOException exception) {
                        throw failure("Cannot load lineage documents", exception);
                    }
                });
    }

    private List<LineageStoredDocumentDO> readStoredDocuments(
            Map<String, LineageStoredDocumentDO> previous)
            throws SQLException, java.io.IOException {
        List<LineageStoredDocumentDO> result = new ArrayList<>();
        int reused = 0;
        for (var row : mapper.documents(table(DOCUMENTS_TABLE))) {
            List<LineageIssue> issues = json.readValue(row.issues(), ISSUES);
            Instant updatedAt =
                    row.updatedAt() == null ? Instant.EPOCH : row.updatedAt().toInstant();
            LineageStoredDocumentDO old = previous.get(row.id());
            if (sameStoredDocument(old, row, issues, updatedAt)) {
                result.add(old);
                reused++;
                continue;
            }
            byte[] original = payload(row.originalKey());
            LineageDocumentDO normalized =
                    json.readValue(
                            payload(row.normalizedKey()), LineageDocumentDO.class);
            try {
                result.add(
                        LineageStoredDocumentDO.fromOriginalJson(
                                new LineageDocumentIdentityDO(row.id(), row.line(), row.filename(), row.hash()),
                                original,
                                normalized,
                                issues,
                                updatedAt));
            } catch (IllegalArgumentException exception) {
                throw new java.io.IOException(
                        "Invalid persisted original JSON: " + row.id(), exception);
            }
        }
        LOG.info(
                "Lineage documents loaded={} reused={} total={}",
                result.size() - reused,
                reused,
                result.size());
        return List.copyOf(result);
    }

    private boolean sameStoredDocument(
            LineageStoredDocumentDO old,
            LineageDocumentEntity row,
            List<LineageIssue> issues,
            Instant updatedAt)
            throws SQLException {
        // 应用写入在同一事务中替换正文载荷与文档元数据行。
        // 不能只比较内容摘要；更正业务归属可能保持原始 JSON 摘要不变。
        if (old == null || !Objects.equals(old.hash(), row.hash())
                || !Objects.equals(old.line(), row.line()) || !Objects.equals(old.filename(), row.filename())) {
            return false;
        }
        if (!Objects.equals(old.updatedAt(), updatedAt) || !old.issues().equals(issues)
                || !Objects.equals("original:" + old.id() + ":" + old.hash(), row.originalKey())
                || !Objects.equals("normalized:" + old.id() + ":" + old.hash(), row.normalizedKey())) {
            return false;
        }
        return sameDocumentIdentity(old, row);
    }

    private boolean sameDocumentIdentity(LineageStoredDocumentDO old, LineageDocumentEntity row) {
        Map<String, Object> metadata = old.normalized().metadata();
        return Objects.equals(text(metadata.get("application")), text(row.application()))
                && Objects.equals(text(metadata.get("import_schema")), text(row.importSchema()))
                && Objects.equals(
                        text(metadata.getOrDefault("identity_version", 1)), row.identityVersion());
    }

    @Override
    public DatabaseRevision revision() {
        try (CoordinationJdbcScope scope = coordination()) {
            return revision(scope.connection());
        } catch (SQLException exception) {
            throw failure("Cannot read database revision", exception);
        }
    }

    private DatabaseRevision revision(Connection connection) throws SQLException {
        try (Statement query = shortQuery(connection);
                ResultSet rows =
                        query.executeQuery(
                                "SELECT epoch,revision,document_revision,catalog_version,publication_id FROM "
                                        + table(DATA_STATE_TABLE)
                                        + " WHERE id=1")) {
            if (!rows.next()) {
                throw new LineageStorageException("Database revision is missing");
            }
            return new DatabaseRevision(
                    rows.getString(1),
                    rows.getLong(2),
                    rows.getLong(3),
                    rows.getLong(4),
                    rows.getString(5));
        }
    }

    @Override
    public LoadedState loadState(boolean includeDocuments) {
        return loadState(includeDocuments, null, Map.of());
    }

    @Override
    public LineagePublicationInputDO loadForPublication(
            DatabaseRevision expected, LineagePublicationLimitsDO limits) {
        Objects.requireNonNull(expected);
        Objects.requireNonNull(limits);
        return transact(
                snapshotTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        var version = revision(connection);
                        if (!expected.equals(version)) {
                            throw new LineageReadVersionException();
                        }
                        limits.require(
                                new LineagePublicationSizeDO(
                                        documentMapper.allCount(table(DOCUMENTS_TABLE)), 0, 0, 0));
                        var sizes = new LinkedHashMap<String, LineagePublicationSizeDO>();
                        var total = new LineagePublicationSizeDO(0, 0, 0, 0);
                        for (var row :
                                documentMapper.publicationSizes(
                                        table(DOCUMENTS_TABLE),
                                        table(PAYLOADS_TABLE),
                                        SQLITE.equals(backend),
                                        limits.maxDocuments() + 1)) {
                            if (row.bytes() < 0) {
                                throw new LineageStorageException(
                                        "Missing publication payload: " + row.id());
                            }
                            var size =
                                    new LineagePublicationSizeDO(
                                            1, row.bytes(), row.derivations(), row.relations());
                            total = total.plus(size);
                            limits.require(total);
                            sizes.put(row.id(), size);
                        }
                        var documents = readStoredDocuments(Map.of());
                        if (documents.size() != sizes.size()) {
                            throw new LineageStorageException(
                                    "Publication documents changed inside their read transaction");
                        }
                        return new LineagePublicationInputDO(
                                new LoadedState(
                                        version,
                                        documents,
                                        loadCatalog(version.catalogVersion())),
                                sizes);
                    } catch (SQLException | java.io.IOException failure) {
                        throw failure("Cannot load admitted publication input", failure);
                    }
                });
    }

    @Override
    public LineagePublicationInputDO visitForPublication(
            DatabaseRevision expected,
            LineagePublicationLimitsDO limits,
            Consumer<LineageStoredDocumentDO> visitor) {
        Objects.requireNonNull(expected);
        Objects.requireNonNull(limits);
        Objects.requireNonNull(visitor);
        return transact(
                snapshotTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        var version = revision(connection);
                        if (!expected.equals(version)) {
                            throw new LineageReadVersionException();
                        }
                        limits.require(
                                new LineagePublicationSizeDO(
                                        documentMapper.allCount(table(DOCUMENTS_TABLE)), 0, 0, 0));
                        var sizes = new LinkedHashMap<String, LineagePublicationSizeDO>();
                        var total = new LineagePublicationSizeDO(0, 0, 0, 0);
                        for (var row :
                                documentMapper.publicationSizes(
                                        table(DOCUMENTS_TABLE),
                                        table(PAYLOADS_TABLE),
                                        SQLITE.equals(backend),
                                        limits.maxDocuments() + 1)) {
                            if (row.bytes() < 0) {
                                throw new LineageStorageException(
                                        "Missing publication payload: " + row.id());
                            }
                            var size =
                                    new LineagePublicationSizeDO(
                                            1, row.bytes(), row.derivations(), row.relations());
                            total = total.plus(size);
                            limits.require(total);
                            sizes.put(row.id(), size);
                        }
                        int count = 0;
                        try (var documents = mapper.publicationDocuments(table(DOCUMENTS_TABLE))) {
                            for (var row : documents) {
                                if (!sizes.containsKey(row.id())) {
                                    throw new LineageStorageException(
                                            "Unadmitted publication document");
                                }
                                var issues = json.readValue(row.issues(), ISSUES);
                                var original = payload(row.originalKey());
                                var normalized =
                                        json.readValue(
                                                payload(row.normalizedKey()),
                                                LineageDocumentDO.class);
                                visitor.accept(
                                        LineageStoredDocumentDO.fromOriginalJson(
                                                new LineageDocumentIdentityDO(row.id(), row.line(), row.filename(), row.hash()),
                                                original,
                                                normalized,
                                                issues,
                                                row.updatedAt() == null
                                                        ? Instant.EPOCH
                                                        : row.updatedAt().toInstant()));
                                count++;
                            }
                        }
                        if (count != sizes.size()) {
                            throw new LineageStorageException(
                                    "Publication documents changed inside their read transaction");
                        }
                        return new LineagePublicationInputDO(
                                new LoadedState(
                                        version,
                                        List.of(),
                                        loadCatalog(version.catalogVersion())),
                                sizes);
                    } catch (SQLException | java.io.IOException failure) {
                        throw failure("Cannot stream admitted publication input", failure);
                    }
                });
    }

    @Override
    public LoadedState loadState(
            boolean includeDocuments,
            DatabaseRevision previousRevision,
            Map<String, LineageStoredDocumentDO> previousDocuments) {
        return transact(
                snapshotTransactions,
                () -> {
                    try (Connection connection = connection()) {

                        DatabaseRevision version = revision(connection);
                        CatalogBundle catalog = loadCatalog(version.catalogVersion());
                        boolean sameEpoch = previousRevision != null
                                && version.epoch().equals(previousRevision.epoch());
                        boolean reusable = sameEpoch
                                && version.documentRevision() >= previousRevision.documentRevision()
                                && (version.revision() > previousRevision.revision() || version.equals(previousRevision));
                        List<LineageStoredDocumentDO> documents;
                        if (includeDocuments) {
                            documents =
                                    readStoredDocuments(reusable ? previousDocuments : Map.of());
                        } else {
                            documents = List.of();
                        }

                        return new LoadedState(version, documents, catalog);
                    } catch (SQLException | java.io.IOException exception) {
                        throw failure("Cannot load consistent lineage state", exception);
                    }
                });
    }

    private CatalogBundle loadCatalog(long version)
            throws SQLException, JsonProcessingException {
        CatalogBundle published =
                version == 0
                        ? new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty())
                        : catalogRelease(version);
        // 当前湖表映射直接取表内记录；目录记录提供已生效的名称与DQC元数据。
        return new CatalogBundle(
                loadMappings(published.mapper()), published.dictionary(), published.metadata());
    }

    private long databaseMillis(Connection connection) throws SQLException {
        String sql =
                SQLITE.equals(backend)
                        ? "SELECT CAST(strftime('%s','now') AS INTEGER)*1000"
                        : "SELECT CAST(EXTRACT(EPOCH FROM clock_timestamp())*1000 AS BIGINT)";
        try (Statement query = shortQuery(connection);
                ResultSet rows = query.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    @Override
    public WriteLease acquireWrite(String owner, long durationMillis) {
        boolean invalidOwner = owner == null || owner.isBlank() || owner.length() > 200;
        if (invalidOwner || durationMillis < 1000 || durationMillis > 3600000) {
            throw new IllegalArgumentException("Invalid write lease identity or duration");
        }
        try (CoordinationJdbcScope scope = coordination()) {
            scope.connection().setAutoCommit(false);
            try {
                long now = databaseMillis(scope.connection());
                try (PreparedStatement update =
                        shortQuery(
                                scope.connection(),
                                UPDATE_SQL
                                        + table(WRITE_COORDINATION_TABLE)
                                        + " SET owner=?,fence=fence+1,lease_until=? WHERE id=1 AND (owner IS NULL OR lease_until<=?)")) {
                    update.setString(1, owner);
                    update.setLong(2, now + durationMillis);
                    update.setLong(3, now);
                    if (update.executeUpdate() != 1) {
                        throw new WriterBusyException();
                    }
                }
                long fence;
                try (Statement query = shortQuery(scope.connection());
                        ResultSet rows =
                                query.executeQuery(
                                        "SELECT fence FROM "
                                                + table(WRITE_COORDINATION_TABLE)
                                                + " WHERE id=1")) {
                    rows.next();
                    fence = rows.getLong(1);
                }
                scope.connection().commit();
                return new WriteLease(owner, fence, durationMillis);
            } catch (Exception | Error exception) {
                rollback(scope.connection(), exception);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("Cannot acquire database writer", exception);
        }
    }

    @Override
    public boolean renewWrite(WriteLease lease) {
        try (CoordinationJdbcScope scope = coordination()) {
            long now = databaseMillis(scope.connection());
            try (PreparedStatement update =
                    shortQuery(
                            scope.connection(),
                            UPDATE_SQL
                                    + table(WRITE_COORDINATION_TABLE)
                                    + " SET lease_until=? WHERE id=1 AND owner=? AND fence=? AND lease_until>?")) {
                update.setLong(1, now + lease.durationMillis());
                update.setString(2, lease.owner());
                update.setLong(3, lease.fencingToken());
                update.setLong(4, now);
                return update.executeUpdate() == 1;
            }
        } catch (SQLException exception) {
            throw failure("Cannot renew database writer", exception);
        }
    }

    @Override
    public void releaseWrite(WriteLease lease) {
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement update =
                        shortQuery(
                                scope.connection(),
                                UPDATE_SQL
                                        + table(WRITE_COORDINATION_TABLE)
                                        + " SET owner=NULL,lease_until=0 WHERE id=1 AND owner=? AND fence=?")) {
            update.setString(1, lease.owner());
            update.setLong(2, lease.fencingToken());
            update.executeUpdate();
        } catch (SQLException exception) {
            throw failure("Cannot release database writer", exception);
        }
    }

    private void lockWriter(Connection connection, WriteLease lease, DatabaseRevision expected)
            throws SQLException {
        long now = databaseMillis(connection);
        // 整个发布事务期间锁定该行，避免当前事务仍在提交时，
        // 接管实例已获取新的 fencing token 并开始写入。
        try (PreparedStatement lock =
                shortQuery(
                        connection,
                        UPDATE_SQL
                                + table(WRITE_COORDINATION_TABLE)
                                + " SET lease_until=? WHERE id=1 AND owner=? AND fence=? AND lease_until>?")) {
            lock.setLong(1, now + lease.durationMillis());
            lock.setString(2, lease.owner());
            lock.setLong(3, lease.fencingToken());
            lock.setLong(4, now);
            if (lock.executeUpdate() != 1) {
                throw new IllegalStateException("数据写入资格已失效，请重新读取数据后重试。");
            }
        }
        if (!expected.equals(revision(connection))) {
            throw new IllegalStateException("数据库数据已变化，请刷新后重试。");
        }
    }

    private DatabaseRevision advanceRevision(
            Connection connection,
            DatabaseRevision expected,
            WriteLease lease,
            boolean documentsChanged,
            long catalogVersion)
            throws SQLException {
        DatabaseRevision next =
                new DatabaseRevision(
                        expected.epoch(),
                        expected.revision() + 1,
                        expected.documentRevision() + (documentsChanged ? 1 : 0),
                        catalogVersion,
                        UUID.randomUUID().toString());
        try (PreparedStatement update =
                connection.prepareStatement(
                        UPDATE_SQL
                                + table(DATA_STATE_TABLE)
                                + " SET revision=?,document_revision=?,publication_id=? WHERE id=1 AND epoch=? AND revision=? AND publication_id=?")) {
            update.setLong(1, next.revision());
            update.setLong(2, next.documentRevision());
            update.setString(3, next.publicationId());
            update.setString(4, expected.epoch());
            update.setLong(5, expected.revision());
            update.setString(6, expected.publicationId());
            if (update.executeUpdate() != 1) {
                throw new IllegalStateException("Database publication changed");
            }
        }
        insertPublication(connection, lease, next);
        return next;
    }

    private void insertPublication(Connection connection, WriteLease lease, DatabaseRevision next)
            throws SQLException {
        try (PreparedStatement insert =
                shortQuery(
                        connection,
                        INSERT_INTO_SQL
                                + table(OPERATION_PUBLICATIONS_TABLE)
                                + "(operation_id,epoch,revision,document_revision,catalog_version,publication_id) VALUES (?,?,?,?,?,?)")) {
            insert.setString(1, lease.owner());
            insert.setString(2, next.epoch());
            insert.setLong(3, next.revision());
            insert.setLong(4, next.documentRevision());
            insert.setLong(5, next.catalogVersion());
            insert.setString(6, next.publicationId());
            insert.executeUpdate();
        }
    }

    @Override
    public DatabaseRevision recordUnchanged(WriteLease lease, DatabaseRevision expected) {
        try (CoordinationJdbcScope scope = coordination()) {
            scope.connection().setAutoCommit(false);
            try {
                lockWriter(scope.connection(), lease, expected);
                insertPublication(scope.connection(), lease, expected);
                scope.connection().commit();
                return expected;
            } catch (Exception | Error exception) {
                rollback(scope.connection(), exception);
                throw exception;
            }
        } catch (SQLException exception) {
            throw failure("Cannot record unchanged operation", exception);
        }
    }

    @Override
    public DatabaseRevision committedRevision(String operationId) {
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement query =
                        shortQuery(
                                scope.connection(),
                                "SELECT epoch,revision,document_revision,catalog_version,publication_id FROM "
                                        + table(OPERATION_PUBLICATIONS_TABLE)
                                        + " WHERE operation_id=?")) {
            query.setString(1, operationId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next()
                        ? new DatabaseRevision(
                                rows.getString(1),
                                rows.getLong(2),
                                rows.getLong(3),
                                rows.getLong(4),
                                rows.getString(5))
                        : null;
            }
        } catch (SQLException exception) {
            throw failure("Cannot reconcile database publication", exception);
        }
    }

    private void sharedKind(String kind) {
        if (!List.of("jobs", "job-inputs", "uploads", "storage").contains(kind)) {
            throw new IllegalArgumentException("Unsupported shared record kind");
        }
    }

    @Override
    public LineageSharedRecordDO sharedRecord(String kind, String id) {
        sharedKind(kind);
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement query =
                        shortQuery(
                                scope.connection(),
                                SELECT_SHARED_RECORD_SQL
                                        + table(SHARED_RECORDS_TABLE)
                                        + " WHERE kind=? AND id=?")) {
            query.setString(1, kind);
            query.setString(2, id);
            long now = databaseMillis(scope.connection());
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? sharedRecord(kind, rows, now) : null;
            }
        } catch (SQLException | JsonProcessingException exception) {
            throw failure("Cannot read shared control state", exception);
        }
    }

    private LineageSharedRecordDO sharedRecord(String kind, ResultSet rows, long now)
            throws SQLException, JsonProcessingException {
        return new LineageSharedRecordDO(
                kind,
                rows.getString(1),
                rows.getLong(2),
                json.readValue(rows.getString(3), new TypeReference<Map<String, Object>>() {}),
                rows.getLong(4),
                rows.getLong(5),
                now);
    }

    @Override
    public List<LineageSharedRecordDO> sharedRecords(String kind, boolean activeOnly, int limit) {
        sharedKind(kind);
        if (limit < 1 || limit > 5000) {
            throw new IllegalArgumentException("Invalid shared record page size");
        }
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement query =
                        shortQuery(
                                scope.connection(),
                                SELECT_SHARED_RECORD_SQL
                                        + table(SHARED_RECORDS_TABLE)
                                        + " WHERE kind=?"
                                        + (activeOnly ? " AND active=1" : "")
                                        + " ORDER BY updated_at DESC,id LIMIT ?")) {
            query.setString(1, kind);
            query.setInt(2, limit);
            long now = databaseMillis(scope.connection());
            List<LineageSharedRecordDO> result = new ArrayList<>();
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(sharedRecord(kind, rows, now));
                }
            }
            return List.copyOf(result);
        } catch (SQLException | JsonProcessingException exception) {
            throw failure("Cannot list shared control state", exception);
        }
    }

    @Override
    public List<LineageSharedRecordDO> expiredSharedRecords(String kind, int limit) {
        sharedKind(kind);
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid expiration page size");
        }
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement query =
                        shortQuery(
                                scope.connection(),
                                SELECT_SHARED_RECORD_SQL
                                        + table(SHARED_RECORDS_TABLE)
                                        + " WHERE kind=? AND active=0 AND expires_at>0 AND expires_at<=? ORDER BY expires_at LIMIT ?")) {
            long now = databaseMillis(scope.connection());
            query.setString(1, kind);
            query.setLong(2, now);
            query.setInt(3, limit);
            List<LineageSharedRecordDO> result = new ArrayList<>();
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(sharedRecord(kind, rows, now));
                }
            }
            return List.copyOf(result);
        } catch (SQLException | JsonProcessingException exception) {
            throw failure("Cannot list expired shared control state", exception);
        }
    }

    @Override
    public LineageSharedRecordDO createSharedRecord(
            String kind,
            String id,
            Map<String, Object> data,
            boolean active,
            long reservedBytes,
            LineageSharedRecordLimitsDO limits) {
        sharedKind(kind);
        validateSharedRecordLimits(id, reservedBytes, limits);
        try (CoordinationJdbcScope scope = coordination()) {
            scope.connection().setAutoCommit(false);
            try {
                try (PreparedStatement lock =
                        shortQuery(
                                scope.connection(),
                                UPDATE_SQL
                                        + table("shared_record_locks")
                                        + " SET generation=generation+1 WHERE kind=?")) {
                    lock.setString(1, kind);
                    if (lock.executeUpdate() != 1) {
                        throw new LineageStorageException("Shared record lock is missing");
                    }
                }
                try (PreparedStatement query =
                        shortQuery(
                                scope.connection(),
                                "SELECT COUNT(*),COALESCE(SUM(reserved_bytes),0) FROM "
                                        + table(SHARED_RECORDS_TABLE)
                                        + " WHERE kind=? AND active=1")) {
                    query.setString(1, kind);
                    try (ResultSet rows = query.executeQuery()) {
                        rows.next();
                        if (active && exceedsSharedQuota(rows, limits, reservedBytes)) {
                            throw new IllegalStateException("共享任务或暂存额度已用满，请等待已有批次完成。");
                        }
                    }
                }
                long now = databaseMillis(scope.connection());
                long expires = limits.ttlMillis() == 0 ? 0 : Math.addExact(now, limits.ttlMillis());
                try (PreparedStatement insert =
                        shortQuery(
                                scope.connection(),
                                INSERT_INTO_SQL
                                        + table(SHARED_RECORDS_TABLE)
                                        + "(kind,id,version,payload,active,reserved_bytes,updated_at,expires_at) VALUES (?,?,1,?,?,?,?,?)")) {
                    insert.setString(1, kind);
                    insert.setString(2, id);
                    insert.setString(3, json.writeValueAsString(data));
                    insert.setInt(4, active ? 1 : 0);
                    insert.setLong(5, reservedBytes);
                    insert.setLong(6, now);
                    insert.setLong(7, expires);
                    insert.executeUpdate();
                }
                var created = new LineageSharedRecordDO(kind, id, 1, data, now, expires, now);
                historyWriter.created(scope.connection(), created);
                scope.connection().commit();
                return created;
            } catch (Exception | Error exception) {
                rollback(scope.connection(), exception);
                throw exception;
            }
        } catch (SQLException | JsonProcessingException exception) {
            throw failure("Cannot create shared control state", exception);
        }
    }

    private void validateSharedRecordLimits(
            String id,
            long reservedBytes,
            LineageSharedRecordLimitsDO limits) {
        boolean invalidReservation = id == null || !id.matches("[A-Za-z0-9:_-]{1,200}")
                || reservedBytes < 0;
        if (invalidReservation || limits.ttlMillis() < 0 || limits.maxActive() < 0
                || limits.maxReservedBytes() < 0) {
            throw new IllegalArgumentException("Invalid shared record limits");
        }
    }

    private boolean exceedsSharedQuota(
            ResultSet rows,
            LineageSharedRecordLimitsDO limits,
            long reservedBytes) throws SQLException {
        return (limits.maxActive() > 0 && rows.getLong(1) >= limits.maxActive())
                || (limits.maxReservedBytes() > 0 && rows.getLong(2) + reservedBytes > limits.maxReservedBytes());
    }

    @Override
    public LineageSharedRecordDO updateSharedRecord(
            LineageSharedRecordDO expected,
            Map<String, Object> data,
            boolean active,
            long reservedBytes,
            long ttlMillis) {
        sharedKind(expected.kind());
        if (reservedBytes < 0 || ttlMillis < 0) {
            throw new IllegalArgumentException("Invalid shared record limits");
        }
        try (CoordinationJdbcScope scope = coordination()) {
            boolean terminal = historyWriter.terminal(expected.kind(), active, data);
            if (terminal) {
                scope.connection().setAutoCommit(false);
            }
            try {
                long now = databaseMillis(scope.connection());
                long expires = ttlMillis == 0 ? 0 : Math.addExact(now, ttlMillis);
                try (PreparedStatement update =
                        shortQuery(
                                scope.connection(),
                                UPDATE_SQL
                                        + table(SHARED_RECORDS_TABLE)
                                        + " SET version=version+1,payload=?,active=?,reserved_bytes=?,updated_at=?,expires_at=? WHERE kind=? AND id=? AND version=?"
                                        + " AND reserved_bytes>=? AND (active=1 OR ?=0)")) {
                    update.setString(1, json.writeValueAsString(data));
                    update.setInt(2, active ? 1 : 0);
                    update.setLong(3, reservedBytes);
                    update.setLong(4, now);
                    update.setLong(5, expires);
                    update.setString(6, expected.kind());
                    update.setString(7, expected.id());
                    update.setLong(8, expected.version());
                    update.setLong(9, reservedBytes);
                    update.setInt(10, active ? 1 : 0);
                    if (update.executeUpdate() != 1) {
                        throw new IllegalStateException("共享状态已变化，请刷新后重试。");
                    }
                    var updated = new LineageSharedRecordDO(
                            expected.kind(),
                            expected.id(),
                            expected.version() + 1,
                            data,
                            now,
                            expires,
                            now);
                    if (terminal) {
                        historyWriter.finished(scope.connection(), updated);
                        scope.connection().commit();
                    }
                    return updated;
                }
            } catch (Exception | Error exception) {
                if (terminal) {
                    rollback(scope.connection(), exception);
                }
                throw exception;
            }
        } catch (SQLException | JsonProcessingException exception) {
            throw failure("Cannot update shared control state", exception);
        }
    }

    @Override
    public boolean deleteSharedRecord(LineageSharedRecordDO expected) {
        sharedKind(expected.kind());
        try (CoordinationJdbcScope scope = coordination();
                PreparedStatement delete =
                        shortQuery(
                                scope.connection(),
                                "DELETE FROM "
                                        + table(SHARED_RECORDS_TABLE)
                                        + " WHERE kind=? AND id=? AND version=?")) {
            delete.setString(1, expected.kind());
            delete.setString(2, expected.id());
            delete.setLong(3, expected.version());
            return delete.executeUpdate() == 1;
        } catch (SQLException exception) {
            throw failure("Cannot delete shared control state", exception);
        }
    }

    private boolean retryableConnectionFailure(LineageStorageException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (!(cause instanceof SQLException sqlException)) {
                continue;
            }
            if (retryableSqlConnection(sqlException)) {
                return true;
            }
        }
        return false;
    }

    private boolean retryableSqlConnection(SQLException sqlException) {
        for (SQLException current = sqlException;
                current != null;
                current = current.getNextException()) {
            if (current instanceof SQLRecoverableException
                    || current instanceof SQLTransientConnectionException) {
                return true;
            }
            String state = current.getSQLState();
            if (state != null && (state.startsWith("08") || STOPPED_SERVER_STATES.contains(state))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public TableNameMapper loadTableNameMapper(Supplier<TableNameMapper> fallback) {
        return transact(
                writeTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        long version = catalogVersion();
                        TableNameMapper loaded =
                                loadMappings(
                                        version == 0
                                                ? TableNameMapper.empty()
                                                : catalogRelease(version).mapper());
                        return version == 0 && loaded.mappings().isEmpty()
                                ? fallback.get()
                                : loaded;
                    } catch (Exception exception) {
                        throw failure("Cannot load table mappings", exception);
                    }
                });
    }

    @Override
    public TableNameMapper loadTableNameMapper(
            DatabaseRevision expected, TableNameMapper settings) {
        return transact(
                snapshotTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        if (!expected.equals(revision(connection))) {
                            throw new LineageReadVersionException();
                        }
                        return loadMappings(settings);
                    } catch (SQLException | JsonProcessingException exception) {
                        throw failure("Cannot read current table mappings", exception);
                    }
                });
    }

    private TableNameMapper loadMappings(TableNameMapper settings) throws JsonProcessingException {
        Map<String, String> mappings = new LinkedHashMap<>();
        Map<String, Collection<String>> sheets = new LinkedHashMap<>();
        for (var row : mapper.mappings(table(FSIS_TABLE_MAPPINGS_TABLE))) {
            mappings.put(row.sourceTable(), row.targetTable());
            sheets.put(
                    row.sourceTable(),
                    json.readValue(row.sourceSheets(), new TypeReference<List<String>>() {}));
        }
        var summary = settings.summary();
        return new TableNameMapper(
                mappings,
                sheets,
                text(summary.get("workbook")),
                text(summary.get(FINGERPRINT_KEY)),
                "database",
                (String) summary.get("initialized_at"));
    }

    @Override
    public NameDictionary loadNameDictionary(Supplier<NameDictionary> fallback) {
        return transact(
                writeTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        long version = catalogVersion();
                        return version == 0
                                ? fallback.get()
                                : catalogRelease(version).dictionary();
                    } catch (Exception exception) {
                        throw failure("Cannot load name dictionary", exception);
                    }
                });
    }

    @Override
    public long initializeCatalog(CatalogBundle initial) {
        return transact(
                writeTransactions,
                () -> {
                    try (Connection connection = connection()) {

                        long version = catalogVersion();
                        if (version == 0
                                && (!initial.mapper().mappings().isEmpty()
                                        || !initial.dictionary().entries().isEmpty())) {
                            advanceCatalogVersion(0);
                            clearTable(FSIS_TABLE_MAPPINGS_TABLE);
                            initializeMappings(connection, initial.mapper());
                            insertCatalogRelease(
                                    1,
                                    initial,
                                    "Initial database catalog / migration baseline");
                            mapper.deletePreviousCatalogs(table(CATALOG_RELEASES_TABLE), 1);
                            version = 1;
                        }

                        return version;
                    } catch (SQLException | JsonProcessingException exception) {
                        throw failure("Cannot initialize catalog history", exception);
                    }
                });
    }

    @Override
    public long publishCatalog(long expectedVersion, CatalogBundle next, String note) {
        WriteLease lease = acquireWrite(UUID.randomUUID().toString(), 120000);
        try {
            DatabaseRevision expected = revision();
            if (expected.catalogVersion() != expectedVersion) {
                throw new IllegalStateException("Catalog changed; preview again");
            }
            return publishCatalog(next, note, lease, expected).catalogVersion();
        } finally {
            releaseWriteQuietly(lease);
        }
    }

    @Override
    public DatabaseRevision publishCatalog(
            CatalogBundle next, String note, WriteLease lease, DatabaseRevision expected) {
        return publishCatalog(next, note, lease, expected, null);
    }

    @Override
    public DatabaseRevision publishCatalog(
            CatalogBundle next,
            String note,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection) {
        return publishCatalog(next, note, lease, expected, queryProjection, () -> {});
    }

    @Override
    public DatabaseRevision publishCatalog(
            CatalogBundle next,
            String note,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection,
            Runnable checkpoint) {
        return transact(
                writeTransactions,
                () -> {
                    checkpoint.run();
                    long expectedVersion = expected.catalogVersion();
                    try (Connection connection = connection()) {

                        lockWriter(connection, lease, expected);
                        advanceCatalogVersion(expectedVersion);
                        clearTable(FSIS_TABLE_MAPPINGS_TABLE);
                        initializeMappings(connection, next.mapper());
                        insertCatalogRelease(expectedVersion + 1, next, note);
                        mapper.deletePreviousCatalogs(
                                table(CATALOG_RELEASES_TABLE), expectedVersion + 1);
                        DatabaseRevision published =
                                advanceRevision(
                                        connection, expected, lease, false, expectedVersion + 1);
                        if (queryProjection != null) {
                            new LineageQueryProjectionWriter(
                                            connection,
                                            importMapper,
                                            json,
                                            this::table,
                                            GAUSSDB.equals(backend))
                                    .write(queryProjection, published, checkpoint);
                        }
                        checkpoint.run();

                        return published;
                    } catch (SQLException | JsonProcessingException exception) {
                        throw failure("Cannot publish catalog", exception);
                    }
                });
    }

    private CatalogBundle catalogRelease(long version)
            throws SQLException, JsonProcessingException {
        var row = mapper.catalogRelease(table(CATALOG_RELEASES_TABLE), version);
        if (row == null) {
            throw new IllegalArgumentException("Unknown catalog version: " + version);
        }
        CatalogBundle release =
                CatalogBundle.restore(
                        json.readValue(row.payload(), new TypeReference<Map<String, Object>>() {}));
        TableNameMapper mappings = release.mapper();
        Map<String, Collection<String>> sheets = new LinkedHashMap<>();
        for (String source : mappings.mappings().keySet()) {
            sheets.put(source, mappings.sheets(source));
        }
        TableNameMapper loaded =
                new TableNameMapper(
                        mappings.mappings(),
                        sheets,
                        text(mappings.summary().get("workbook")),
                        text(mappings.summary().get(FINGERPRINT_KEY)),
                        "database",
                        row.mappingInitializedAt() == null
                                ? null
                                : row.mappingInitializedAt().toInstant().toString());
        return new CatalogBundle(loaded, release.dictionary(), release.metadata());
    }

    private long catalogVersion() throws SQLException {
        Long version = mapper.catalogVersion(table(DATA_STATE_TABLE));
        if (version == null) {
            throw new LineageStorageException("Catalog version is missing");
        }
        return version;
    }

    private void advanceCatalogVersion(long expected) throws SQLException {
        if (mapper.advanceCatalog(table(DATA_STATE_TABLE), expected) != 1) {
            throw new IllegalStateException(
                    "Catalog changed in the database; restart this instance and preview again");
        }
    }

    private void insertCatalogRelease(
            long version, CatalogBundle bundle, String note)
            throws SQLException, JsonProcessingException {
        Timestamp now = Timestamp.from(Instant.now());
        mapper.insertCatalog(
                table(CATALOG_RELEASES_TABLE),
                new LineageCatalogReleaseEntity(
                        version,
                        nullable(note),
                        now,
                        json.writeValueAsString(
                                result(
                                        "name_entries",
                                        bundle.dictionary().entries().size(),
                                        "mapping_entries",
                                        bundle.mapper().mappings().size(),
                                        FINGERPRINT_KEY,
                                        bundle.fingerprint())),
                        json.writeValueAsString(bundle.content()),
                        version == 0 ? null : now));
    }

    private void clearTable(String name) throws SQLException {
        mapper.clear(table(name));
    }

    @Override
    public void replaceAll(List<LineageStoredDocumentDO> documents, LineageGraph graph) {
        replaceAll(documents, graph, ignored -> {});
    }

    @Override
    public void replaceAll(
            List<LineageStoredDocumentDO> documents,
            LineageGraph graph,
            Consumer<ImportProgress> progress) {
        WriteLease lease = acquireWrite(UUID.randomUUID().toString(), 120000);
        try {
            replaceAll(documents, graph, progress, lease, revision());
        } finally {
            releaseWriteQuietly(lease);
        }
    }

    private void releaseWriteQuietly(WriteLease lease) {
        try {
            releaseWrite(lease);
        } catch (RuntimeException exception) {
            LOG.warn("Writer release failed; the lease will expire", exception);
        }
    }

    @Override
    public DatabaseRevision replaceAll(
            List<LineageStoredDocumentDO> documents,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected) {
        return transact(
                writeTransactions,
                () -> {
                    long started = System.nanoTime();
                    logWriteMemory("start", started, documents.size());
                    progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在准备写入数据"));
                    try (Connection connection = connection()) {

                        lockWriter(connection, lease, expected);
                        deleteProjection();
                        progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在写入文档"));
                        insertDocuments(connection, documents);
                        logWriteMemory(DOCUMENTS_TABLE, started, documents.size());
                        progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在写入表和字段"));
                        insertEntities(
                                connection, graph.streamEntityRecordsForStorage().iterator());
                        logWriteMemory(ENTITIES_TABLE, started, documents.size());
                        progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在写入加工定义"));
                        insertDerivations(
                                connection, graph.streamDerivationRecordsForStorage().iterator());
                        logWriteMemory(DERIVATIONS_TABLE, started, documents.size());
                        progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在写入血缘关系"));
                        insertRelations(
                                connection, graph.streamRelationRecordsForStorage().iterator());
                        logWriteMemory(RELATIONS_TABLE, started, documents.size());
                        progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在保存数据提示和导入记录"));
                        insertIssues(connection, graph.issues());
                        DatabaseRevision published =
                                advanceRevision(
                                        connection,
                                        expected,
                                        lease,
                                        true,
                                        expected.catalogVersion());
                        progress.accept(new ImportProgress("committing", 0, 0, "", "正在提交数据，请等待完成"));
                        logWriteMemory("commit-ready", started, documents.size());

                        return published;
                    } catch (Exception exception) {
                        if (exception instanceof IllegalStateException conflict) {
                            throw conflict;
                        }
                        throw failure("Cannot commit lineage import", exception);
                    }
                });
    }

    private static void logWriteMemory(String stage, long started, int documents) {
        Runtime runtime = Runtime.getRuntime();
        LOG.info(
                "Lineage write stage={} documents={} elapsed_ms={} heap_used_mib={} batch_rows={} batch_parameter_mib={}",
                stage,
                documents,
                (System.nanoTime() - started) / 1_000_000L,
                (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024,
                BoundedJdbcBatch.MAX_ROWS,
                BoundedJdbcBatch.MAX_BYTES / 1024 / 1024);
    }

    @Override
    public DatabaseRevision applyChanges(
            List<LineageStoredDocumentDO> changedDocuments,
            List<String> removedDocuments,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected) {
        return applyChanges(
                changedDocuments, removedDocuments, graph, progress, lease, expected, null);
    }

    @Override
    public DatabaseRevision applyChanges(
            List<LineageStoredDocumentDO> changedDocuments,
            List<String> removedDocuments,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection) {
        return applyChanges(
                new LineageDocumentChangesDO(changedDocuments, removedDocuments),
                graph,
                progress,
                lease,
                expected,
                queryProjection,
                () -> {});
    }

    @Override
    public DatabaseRevision applyChanges(
            LineageDocumentChangesDO changes,
            LineageGraph graph,
            Consumer<ImportProgress> progress,
            WriteLease lease,
            DatabaseRevision expected,
            MappedLineageGraph queryProjection,
            Runnable checkpoint) {
        return transact(
                writeTransactions,
                () -> {
                    checkpoint.run();
                    long started = System.nanoTime();
                    progress.accept(new ImportProgress(PHASE_WRITING, 0, 0, "", "正在比较新增、修改及受影响的数据"));
                    try (Connection connection = connection()) {

                        lockWriter(connection, lease, expected);
                        IncrementalProjectionWriter writer =
                                new IncrementalProjectionWriter(
                                        connection,
                                        importMapper,
                                        json,
                                        this::table,
                                        GAUSSDB.equals(backend),
                                        progress);
                        long rows = writer.write(changes, graph);
                        DatabaseRevision published =
                                advanceRevision(
                                        connection,
                                        expected,
                                        lease,
                                        true,
                                        expected.catalogVersion());
                        if (queryProjection != null) {
                            progress.accept(
                                    new ImportProgress(PHASE_WRITING, 0, 0, "", "正在更新查询数据（待整批提交）"));
                            new LineageQueryProjectionWriter(
                                            connection,
                                            importMapper,
                                            json,
                                            this::table,
                                            GAUSSDB.equals(backend))
                                    .write(queryProjection, published, checkpoint, changes.applicationReassignment());
                        }
                        checkpoint.run();

                        progress.accept(new ImportProgress("committing", 0, 0, "", "变更已写入，正在整批提交"));

                        LOG.info(
                                "Lineage incremental write changed_documents={} removed_documents={} executed_rows={} elapsed_ms={}",
                                changes.changedDocuments().size(),
                                changes.removedDocuments().size(),
                                rows,
                                (System.nanoTime() - started) / 1_000_000L);
                        return published;
                    } catch (Exception exception) {
                        if (exception instanceof LineagePublicationLimitException limit) {
                            throw limit;
                        }
                        if (exception instanceof IllegalStateException conflict) {
                            throw conflict;
                        }
                        throw failure("Cannot commit incremental lineage import", exception);
                    }
                });
    }

    @Override
    public DatabaseRevision publishQueryProjection(
            MappedLineageGraph queryProjection, WriteLease lease, DatabaseRevision expected) {
        java.util.Objects.requireNonNull(queryProjection, "查询投影不能为空");
        return transact(
                writeTransactions,
                () -> {
                    try (Connection connection = connection()) {
                        lockWriter(connection, lease, expected);
                        new LineageQueryProjectionWriter(
                                        connection,
                                        importMapper,
                                        json,
                                        this::table,
                                        GAUSSDB.equals(backend))
                                .write(queryProjection, expected);
                        insertPublication(connection, lease, expected);
                        return expected;
                    } catch (SQLException | JsonProcessingException exception) {
                        throw failure("Cannot publish query projection", exception);
                    }
                });
    }

    @Override
    public void close() {
        if (ownsDataSource && dataSource instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception exception) {
                throw failure("Cannot close data source", exception);
            }
        }
    }

    private void initializeMappings(Connection connection, TableNameMapper fallback)
            throws SQLException, JsonProcessingException {
        try (BoundedJdbcBatch row =
                new BoundedJdbcBatch(
                        connection.prepareStatement(
                                INSERT_INTO_SQL
                                        + table(FSIS_TABLE_MAPPINGS_TABLE)
                                        + "(source_table,target_table,source_sheets) VALUES (?,?,?)"))) {
            for (Map.Entry<String, String> item : fallback.mappings().entrySet()) {
                row.add(
                        item.getKey(),
                        item.getValue(),
                        json.writeValueAsString(fallback.sheets(item.getKey())));
            }
            row.flush();
        }
    }

    private void deleteProjection() throws SQLException {
        for (String name :
                List.of(
                        RELATIONS_TABLE,
                        DERIVATIONS_TABLE,
                        ISSUES_TABLE,
                        ENTITIES_TABLE,
                        DOCUMENTS_TABLE,
                        PAYLOADS_TABLE)) {
            importMapper.clearProjection(table(name));
        }
    }

    private void insertDocuments(Connection connection, List<LineageStoredDocumentDO> documents)
            throws SQLException, JsonProcessingException {
        String payloadSql = INSERT_INTO_SQL + table(PAYLOADS_TABLE) + "(key,data) VALUES (?,?)";
        String documentSql =
                INSERT_INTO_SQL
                        + table(DOCUMENTS_TABLE)
                        + "(id,line,filename,hash,original_key,normalized_key,issues,updated_at,application,import_schema,identity_version) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
        try (BoundedJdbcBatch payload =
                        new BoundedJdbcBatch(connection.prepareStatement(payloadSql));
                BoundedJdbcBatch document =
                        new BoundedJdbcBatch(connection.prepareStatement(documentSql), payload)) {
            for (LineageStoredDocumentDO item : documents) {
                String originalKey = "original:" + item.id() + ":" + item.hash();
                String normalizedKey = "normalized:" + item.id() + ":" + item.hash();
                payload.add(originalKey, item.originalJsonBytes());
                payload.add(normalizedKey, json.writeValueAsBytes(item.normalized()));
                document.add(
                        item.id(),
                        item.line(),
                        item.filename(),
                        item.hash(),
                        originalKey,
                        normalizedKey,
                        json.writeValueAsString(item.issues()),
                        Timestamp.from(item.updatedAt()),
                        item.normalized().metadata().get("application"),
                        item.normalized().metadata().get("import_schema"),
                        item.normalized().metadata().getOrDefault("identity_version", 1));
            }
            // 先执行被引用正文的批次，再写文档行；最后不足一批的内容也必须先执行。
            document.flush();
        }
    }

    private void insertEntities(Connection connection, Iterator<Map<String, Object>> entities)
            throws SQLException, JsonProcessingException {
        try (BoundedJdbcBatch row =
                new BoundedJdbcBatch(
                        connection.prepareStatement(
                                INSERT_INTO_SQL
                                        + table(ENTITIES_TABLE)
                                        + "(id,type,parent_id,detail) VALUES (?,?,?,?)"))) {
            while (entities.hasNext()) {
                Map<String, Object> item = entities.next();
                row.add(
                        text(item.get("id")),
                        text(item.get("type")),
                        nullable(item.get("parent_id")),
                        json.writeValueAsString(item));
            }
            row.flush();
        }
    }

    private void insertDerivations(Connection connection, Iterator<Map<String, Object>> values)
            throws SQLException, JsonProcessingException {
        try (BoundedJdbcBatch row =
                new BoundedJdbcBatch(
                        connection.prepareStatement(
                                INSERT_INTO_SQL
                                        + table(DERIVATIONS_TABLE)
                                        + "(id,document_id,ordinal,target,detail) VALUES (?,?,?,?,?)"))) {
            while (values.hasNext()) {
                Map<String, Object> item = values.next();
                row.add(
                        text(item.get("id")),
                        text(item.get("document")),
                        number(item.get("index")),
                        text(item.get("target")),
                        json.writeValueAsString(item));
            }
            row.flush();
        }
    }

    private void insertRelations(Connection connection, Iterator<Map<String, Object>> values)
            throws SQLException, JsonProcessingException {
        try (BoundedJdbcBatch row =
                new BoundedJdbcBatch(
                        connection.prepareStatement(
                                INSERT_INTO_SQL
                                        + table(RELATIONS_TABLE)
                                        + "(id,document_id,derivation_id,source,target,source_ordinal,path,business_tag,detail) VALUES (?,?,?,?,?,?,?,?,?)"))) {
            while (values.hasNext()) {
                Map<String, Object> item = values.next();
                row.add(
                        text(item.get("id")),
                        text(item.get("document")),
                        text(item.get("derivation_id")),
                        text(item.get("source")),
                        text(item.get("target")),
                        number(item.get("source_index")),
                        nullable(item.get("path")),
                        nullable(businessTag(item)),
                        json.writeValueAsString(item));
            }
            row.flush();
        }
    }

    private void insertIssues(Connection connection, List<LineageIssue> values)
            throws SQLException, JsonProcessingException {
        try (BoundedJdbcBatch row =
                new BoundedJdbcBatch(
                        connection.prepareStatement(
                                INSERT_INTO_SQL
                                        + table(ISSUES_TABLE)
                                        + "(id,code,severity,document_id,location,message,data) VALUES (?,?,?,?,?,?,?)"))) {
            int index = 0;
            for (LineageIssue item : values) {
                row.add(
                        digestId(item.code(), item.document(), item.location(), index++),
                        item.code(),
                        item.severity().name().toLowerCase(Locale.ROOT),
                        nullable(item.document()),
                        nullable(item.location()),
                        item.message(),
                        json.writeValueAsString(item.data()));
            }
            row.flush();
        }
    }

    private byte[] payload(String key) throws SQLException {
        var row = mapper.payload(table(PAYLOADS_TABLE), key);
        if (row == null) {
            throw new LineageStorageException("Missing payload: " + key);
        }
        return row.data();
    }

    private static TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
        var template = new TransactionTemplate(manager);
        // 数据库发布提交成功后，应用层才能替换内存快照。
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private <T> T transact(TransactionTemplate template, Supplier<T> action) {
        try {
            return template.execute(status -> action.get());
        } catch (org.springframework.dao.DataAccessException
                | org.springframework.transaction.TransactionException failure) {
            throw new LineageStorageException("Lineage database transaction failed", failure);
        }
    }

    private Connection connection() throws SQLException {
        return connection(false);
    }

    private Connection connection(boolean coordination) throws SQLException {
        // 取连接等待由宿主连接池统一管理；SQL 和网络超时在拿到连接后分别设置。
        Connection connection =
                coordination ? dataSource.getConnection() : transactionalSource.getConnection();
        try {
            if (SQLITE.equals(backend)) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("PRAGMA foreign_keys=ON");
                }
            }
            return connection;
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.close();
            } catch (SQLException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    private CoordinationJdbcScope coordination() throws SQLException {
        return new CoordinationJdbcScope(
                connection(true), GAUSSDB.equals(backend), coordinationNetworkMillis);
    }

    private Statement shortQuery(Connection connection) throws SQLException {
        return bounded(connection.createStatement());
    }

    private PreparedStatement shortQuery(Connection connection, String sql) throws SQLException {
        return bounded(connection.prepareStatement(sql));
    }

    private <T extends Statement> T bounded(T statement) throws SQLException {
        try {
            int previous = statement.getQueryTimeout();
            statement.setQueryTimeout(
                    previous > 0
                            ? Math.min(previous, coordinationQuerySeconds)
                            : coordinationQuerySeconds);
            return statement;
        } catch (SQLException | RuntimeException failure) {
            try {
                statement.close();
            } catch (SQLException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    private void rollback(Connection connection, Throwable original) {
        try {
            connection.rollback();
        } catch (SQLException rollback) {
            original.addSuppressed(rollback);
        }
    }

    private String table(String name) {
        if (!List.of(
                        "schema_version",
                        DOCUMENTS_TABLE,
                        PAYLOADS_TABLE,
                        ENTITIES_TABLE,
                        DERIVATIONS_TABLE,
                        RELATIONS_TABLE,
                        ISSUES_TABLE,
                        FSIS_TABLE_MAPPINGS_TABLE,
                        CATALOG_RELEASES_TABLE,
                        DATA_STATE_TABLE,
                        WRITE_COORDINATION_TABLE,
                        OPERATION_PUBLICATIONS_TABLE,
                        SHARED_RECORDS_TABLE,
                        "shared_record_locks",
                        "upload_contents",
                        "import_batch",
                        "import_file",
                        "import_original",
                        "import_move",
                        "query_nodes",
                        "query_edges",
                        "query_aliases",
                        "query_state",
                        "query_records",
                        "query_contents",
                        "query_record_order")
                .contains(name)) {
            throw new IllegalArgumentException("Unknown lineage table");
        }
        return prefix + quote(tablePrefix + name);
    }

    private static String quote(String identifier) {
        return "\"" + identifier + "\"";
    }

    private static String normalizeBackend(String backend) {
        String value = backend == null ? SQLITE : backend.trim().toLowerCase(Locale.ROOT);
        if (!SQLITE.equals(value) && !GAUSSDB.equals(value)) {
            throw new IllegalArgumentException("Unsupported database backend: " + value);
        }
        return value;
    }

    static String businessTag(Map<String, Object> relation) {
        Object logic = relation.get("logic");
        if (logic instanceof Map<?, ?> values) {
            for (String key : List.of("YWGSBM", "YSGSBM", "BIZ_LABEL")) {
                for (Map.Entry<?, ?> item : values.entrySet()) {
                    if (key.equalsIgnoreCase(text(item.getKey()))) {
                        return text(item.getValue());
                    }
                }
            }
        }
        return "";
    }

    private static String digestId(Object... values) {
        return LineageDigestUtils.sha256(
                java.util.Arrays.stream(values)
                        .map(LineageRepositoryImpl::text)
                        .reduce((left, right) -> left + "\0" + right)
                        .orElse(""));
    }

    private static int number(Object value) {
        return value instanceof Number number ? number.intValue() : Integer.parseInt(text(value));
    }

    private static String nullable(Object value) {
        return value == null || text(value).isBlank() ? null : text(value);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private LineageStorageException failure(String message, Exception exception) {
        return exception instanceof LineageStorageException storage
                ? storage
                : new LineageStorageException(message, exception);
    }

    private static Map<String, Object> result(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }
}
