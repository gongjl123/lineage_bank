package com.icbc.val.infrastructure.lineage.local;

import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.common.exception.LineageStorageException;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import java.sql.*;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import static com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION;

/** 本地初始化和测试工厂；不属于内网增量迁入源码。生产仓储只读取已迁移的数据库。 */
public final class LineageLocalStorage {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private final DataSource dataSource;
    private final String backend;
    private final String schema;
    private final String tablePrefix;
    private final String prefix;

    private LineageLocalStorage(DataSource source, String backend, String schema, String tablePrefix) {
        this.dataSource = source;
        this.backend = backend == null ? "sqlite" : backend.trim().toLowerCase(Locale.ROOT);
        if (!List.of("sqlite", "gaussdb").contains(this.backend)) throw new IllegalArgumentException("Unsupported database backend");
        this.schema = schema == null || schema.isBlank() ? "lineage" : schema;
        if (this.backend.equals("gaussdb") && !IDENTIFIER.matcher(this.schema).matches()) throw new IllegalArgumentException("Invalid schema");
        this.tablePrefix = tablePrefix == null ? "" : tablePrefix;
        if (!this.tablePrefix.isEmpty() && (!IDENTIFIER.matcher(this.tablePrefix).matches() || this.tablePrefix.length() > 20))
            throw new IllegalArgumentException("Invalid table prefix");
        this.prefix = this.backend.equals("gaussdb") ? quote(this.schema) + "." : "";
    }

    public static LineageRepositoryImpl open(DataSource dataSource, String backend, String schema) {
        return open(dataSource, backend, schema, new ObjectMapper().findAndRegisterModules());
    }

    public static LineageRepositoryImpl open(DataSource dataSource, String backend, String schema, ObjectMapper json) {
        return open(dataSource, backend, schema, json, true);
    }

    public static LineageRepositoryImpl open(DataSource dataSource, String backend, String schema, ObjectMapper json, boolean initializeSchema) {
        return open(dataSource, backend, schema, json, initializeSchema, "", true);
    }

    public static LineageRepositoryImpl open(DataSource dataSource, String backend, String schema, ObjectMapper json,
                                 boolean initializeSchema, String tablePrefix, boolean ownsDataSource) {
        return open(dataSource, backend, schema, json, initializeSchema, tablePrefix, ownsDataSource, 5, 10000);
    }

    public static LineageRepositoryImpl open(DataSource source, String backend, String schema, ObjectMapper json,
            boolean initialize, String tablePrefix, boolean ownsDataSource,
            int querySeconds, int networkMillis) {
        if (querySeconds < 1 || querySeconds > 60 || networkMillis < 1000 || networkMillis > 120000) throw new IllegalArgumentException("Invalid coordination timeout limits");
        if (initialize) new LineageLocalStorage(source, backend, schema, tablePrefix).initialize();
        return new LineageRepositoryImpl(source, LineageLocalMyBatis.sessions(source),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source), backend, schema, json, tablePrefix, ownsDataSource,
                querySeconds, networkMillis);
    }

    private void initialize() {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
            if (backend.equals("gaussdb")) {
                statement.execute("CREATE SCHEMA IF NOT EXISTS " + quote(schema));
            }
            String blob = backend.equals("gaussdb") ? "BYTEA" : "BLOB";
            String timestamp = backend.equals("gaussdb") ? "TIMESTAMPTZ" : "TIMESTAMP";
            execute(statement,
                    "CREATE TABLE IF NOT EXISTS " + table("schema_version") + " (version INTEGER PRIMARY KEY, created_at " + timestamp + " NOT NULL DEFAULT CURRENT_TIMESTAMP)",
                    "CREATE TABLE IF NOT EXISTS " + table("payloads") + " (key TEXT PRIMARY KEY, data " + blob + " NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("documents") + " (id TEXT PRIMARY KEY,line TEXT NOT NULL,filename TEXT NOT NULL,hash TEXT NOT NULL,original_key TEXT NOT NULL REFERENCES " + table("payloads") + "(key),normalized_key TEXT NOT NULL REFERENCES " + table("payloads") + "(key),issues TEXT NOT NULL,updated_at " + timestamp + " NOT NULL DEFAULT CURRENT_TIMESTAMP,application TEXT,import_schema TEXT,identity_version INTEGER NOT NULL DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS " + table("entities") + " (id TEXT PRIMARY KEY,type TEXT NOT NULL,parent_id TEXT REFERENCES " + table("entities") + "(id),detail TEXT NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("derivations") + " (id TEXT PRIMARY KEY,document_id TEXT NOT NULL REFERENCES " + table("documents") + "(id),ordinal INTEGER NOT NULL,target TEXT NOT NULL REFERENCES " + table("entities") + "(id),detail TEXT NOT NULL,UNIQUE(document_id,ordinal))",
                    "CREATE TABLE IF NOT EXISTS " + table("relations") + " (id TEXT PRIMARY KEY,document_id TEXT NOT NULL REFERENCES " + table("documents") + "(id),derivation_id TEXT NOT NULL REFERENCES " + table("derivations") + "(id),source TEXT NOT NULL REFERENCES " + table("entities") + "(id),target TEXT NOT NULL REFERENCES " + table("entities") + "(id),source_ordinal INTEGER NOT NULL,path TEXT,business_tag TEXT,detail TEXT NOT NULL,UNIQUE(derivation_id,source_ordinal))",
                    "CREATE TABLE IF NOT EXISTS " + table("issues") + " (id TEXT PRIMARY KEY,code TEXT NOT NULL,severity TEXT NOT NULL,document_id TEXT,location TEXT,message TEXT NOT NULL,data TEXT NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("fsis_table_mappings") + " (source_table TEXT PRIMARY KEY,target_table TEXT NOT NULL,source_sheets TEXT NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("catalog_releases") + " (version BIGINT PRIMARY KEY,payload TEXT NOT NULL,summary TEXT NOT NULL,note TEXT,created_at " + timestamp + " NOT NULL,mapping_initialized_at " + timestamp + ")",
                    "CREATE TABLE IF NOT EXISTS " + table("data_state") + " (id INTEGER PRIMARY KEY,epoch TEXT NOT NULL,revision BIGINT NOT NULL,document_revision BIGINT NOT NULL,publication_id TEXT NOT NULL,catalog_version BIGINT NOT NULL DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS " + table("write_coordination") + " (id INTEGER PRIMARY KEY,owner TEXT,fence BIGINT NOT NULL,lease_until BIGINT NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("operation_publications") + " (operation_id TEXT PRIMARY KEY,epoch TEXT NOT NULL,revision BIGINT NOT NULL,document_revision BIGINT NOT NULL,catalog_version BIGINT NOT NULL,publication_id TEXT NOT NULL,created_at " + timestamp + " NOT NULL DEFAULT CURRENT_TIMESTAMP)",
                    "CREATE TABLE IF NOT EXISTS " + table("shared_record_locks") + " (kind TEXT PRIMARY KEY,generation BIGINT NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS " + table("shared_records") + " (kind TEXT NOT NULL,id TEXT NOT NULL,version BIGINT NOT NULL,payload TEXT NOT NULL,active INTEGER NOT NULL,reserved_bytes BIGINT NOT NULL,updated_at BIGINT NOT NULL,expires_at BIGINT NOT NULL,PRIMARY KEY(kind,id))",
                    "CREATE TABLE IF NOT EXISTS " + table("upload_contents") + " (storage_key TEXT PRIMARY KEY,owner_kind TEXT NOT NULL,owner_id TEXT NOT NULL,content " + blob + " NOT NULL,created_at " + timestamp + " NOT NULL DEFAULT CURRENT_TIMESTAMP,FOREIGN KEY(owner_kind,owner_id) REFERENCES " + table("shared_records") + "(kind,id) ON DELETE CASCADE)",
                    "CREATE INDEX IF NOT EXISTS " + quote(tablePrefix + "idx_upload_contents_owner") + " ON " + table("upload_contents") + "(owner_kind,owner_id)");
            int existingVersion = 0;
            try (ResultSet rows = statement.executeQuery("SELECT version FROM " + table("schema_version"))) {
                if (rows.next()) {
                    existingVersion = rows.getInt(1);
                    if (rows.next()) throw new LineageStorageException("Storage contains multiple schema versions");
                }
            }
            try (ResultSet ignored = statement.executeQuery(
                    "SELECT normalized_key FROM " + table("documents") + " WHERE 1=0")) {
                // Java V6 按键保存规范化文档正文；Python V6 使用 graph_data，迁移时需兼容这两种来源。
            } catch (SQLException incompatibleLayout) {
                throw new LineageStorageException("Existing database uses the Python V6 layout; create a new Java database "
                        + "and reimport the source JSON or offline intermediate results", incompatibleLayout);
            }
            if (existingVersion != 0 && existingVersion != SCHEMA_VERSION) {
                throw new LineageStorageException("Storage migration is required before initialization; expected " + SCHEMA_VERSION);
            }
            if (existingVersion == 0) {
                statement.executeUpdate("INSERT INTO " + table("schema_version") + "(version) VALUES (" + SCHEMA_VERSION + ")");
            }
            String epoch = UUID.randomUUID().toString();
            statement.executeUpdate("INSERT INTO " + table("data_state")
                    + "(id,epoch,revision,document_revision,publication_id) SELECT 1,'" + epoch + "',0,0,'" + epoch
                    + "' WHERE NOT EXISTS (SELECT 1 FROM " + table("data_state") + " WHERE id=1)");
            statement.executeUpdate("INSERT INTO " + table("write_coordination")
                    + "(id,owner,fence,lease_until) SELECT 1,NULL,0,0 WHERE NOT EXISTS (SELECT 1 FROM " + table("write_coordination") + " WHERE id=1)");
            for (String kind : List.of("jobs", "job-inputs", "uploads", "storage")) {
                statement.executeUpdate("INSERT INTO " + table("shared_record_locks") + "(kind,generation) SELECT '" + kind
                        + "',0 WHERE NOT EXISTS (SELECT 1 FROM " + table("shared_record_locks") + " WHERE kind='" + kind + "')");
            }
            statement.execute("CREATE INDEX IF NOT EXISTS " + quote(tablePrefix + "idx_shared_records_active")
                    + " ON " + table("shared_records") + "(kind,active,updated_at)");
            // 自引用外键缺少索引时，每删除一个节点都可能扫描全部实体。
            // 显式升级的数据库也需要补齐该索引。
            statement.execute("CREATE INDEX IF NOT EXISTS " + quote(tablePrefix + "idx_entities_parent_id") + " ON "
                    + table("entities") + "(parent_id)");
            // 这些引用索引也用于 SQLite 测试或本地库中的有界读取。
            // PostgreSQL/openGauss 还依赖它们高效检查父记录的外键引用。
            for (String[] reference : List.of(
                    new String[]{"documents", "original_key"},
                    new String[]{"documents", "normalized_key"},
                    new String[]{"derivations", "target"},
                    new String[]{"relations", "document_id"},
                    new String[]{"relations", "source"},
                    new String[]{"relations", "target"})) {
                statement.execute("CREATE INDEX IF NOT EXISTS "
                        + quote(tablePrefix + "idx_" + reference[0] + "_" + reference[1])
                        + " ON " + table(reference[0]) + "(" + quote(reference[1]) + ")");
            }
            connection.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                try { connection.rollback(); } catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                throw failure;
            }
        } catch (SQLException exception) {
            throw new LineageStorageException("Cannot initialize lineage storage", exception);
        }
    }

    private Connection connection() throws SQLException {
        Connection connection = dataSource.getConnection();
        if (backend.equals("sqlite")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA busy_timeout = 10000");
            } catch (SQLException failure) { connection.close(); throw failure; }
        }
        return connection;
    }
    private String table(String name) { return prefix + quote(tablePrefix + name); }
    private static String quote(String name) { return "\"" + name + "\""; }
    private void execute(Statement statement, String... sql) throws SQLException {
        for (String value : sql) {
            statement.execute(value);
        }
    }
}
