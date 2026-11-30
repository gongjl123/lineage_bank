package com.icbc.val.infrastructure.lineage.local;

import com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings;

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
    private static final String CREATE_INDEX_SQL = "CREATE INDEX IF NOT EXISTS ";
    private static final String CREATE_TABLE_SQL = "CREATE TABLE IF NOT EXISTS ";
    private static final String DATA_STATE_TABLE = "data_state";
    private static final String DERIVATIONS_TABLE = "derivations";
    private static final String DOCUMENTS_TABLE = "documents";
    private static final String ENTITIES_TABLE = "entities";
    private static final String INSERT_INTO_SQL = "INSERT INTO ";
    private static final String PAYLOADS_TABLE = "payloads";
    private static final String RELATIONS_TABLE = "relations";
    private static final String SCHEMA_VERSION_KEY = "schema_version";
    private static final String SHARED_RECORDS_TABLE = "shared_records";
    private static final String SHARED_RECORD_LOCKS_TABLE = "shared_record_locks";
    private static final String WRITE_COORDINATION_TABLE = "write_coordination";

    private static final String GAUSSDB = "gaussdb";
    private static final String SQLITE = "sqlite";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private final DataSource dataSource;
    private final String backend;
    private final String schema;
    private final String tablePrefix;
    private final String prefix;

    private LineageLocalStorage(
            DataSource source, String backend, String schema, String tablePrefix) {
        this.dataSource = source;
        this.backend = backend == null ? SQLITE : backend.trim().toLowerCase(Locale.ROOT);
        if (!List.of(SQLITE, GAUSSDB).contains(this.backend)) {
            throw new IllegalArgumentException("Unsupported database backend");
        }
        this.schema = schema == null || schema.isBlank() ? "lineage" : schema;
        if (GAUSSDB.equals(this.backend) && !IDENTIFIER.matcher(this.schema).matches()) {
            throw new IllegalArgumentException("Invalid schema");
        }
        this.tablePrefix = checkedTablePrefix(tablePrefix);
        this.prefix = GAUSSDB.equals(this.backend) ? quote(this.schema) + "." : "";
    }

    private static String checkedTablePrefix(String tablePrefix) {
        String normalized = tablePrefix == null ? "" : tablePrefix;
        if (!normalized.isEmpty()
                && (!IDENTIFIER.matcher(normalized).matches()
                        || normalized.length() > 20)) {
            throw new IllegalArgumentException("Invalid table prefix");
        }
        return normalized;
    }

    public static LineageRepositoryImpl open(DataSource dataSource, String backend, String schema) {
        return open(dataSource, backend, schema, new ObjectMapper().findAndRegisterModules());
    }

    public static LineageRepositoryImpl open(
            DataSource dataSource, String backend, String schema, ObjectMapper json) {
        return open(dataSource, backend, schema, json, true);
    }

    public static LineageRepositoryImpl open(
            DataSource dataSource,
            String backend,
            String schema,
            ObjectMapper json,
            boolean initializeSchema) {
        return open(dataSource, backend, schema, json, initializeSchema, "", true);
    }

    public static LineageRepositoryImpl open(
            DataSource dataSource,
            String backend,
            String schema,
            ObjectMapper json,
            boolean initializeSchema,
            String tablePrefix,
            boolean ownsDataSource) {
        return open(
                dataSource,
                new LineageStorageSettings(backend, schema, json),
                initializeSchema,
                tablePrefix,
                ownsDataSource,
                5,
                10000);
    }

    public static LineageRepositoryImpl open(
            DataSource source,
            LineageStorageSettings settings,
            boolean initialize,
            String tablePrefix,
            boolean ownsDataSource,
            int querySeconds,
            int networkMillis) {
        if (querySeconds < 1
                || querySeconds > 60
                || networkMillis < 1000
                || networkMillis > 120000) {
            throw new IllegalArgumentException("Invalid coordination timeout limits");
        }
        if (initialize) {
            new LineageLocalStorage(source, settings.backend(), settings.schema(), tablePrefix)
                    .initialize();
        }
        return new LineageRepositoryImpl(
                source,
                LineageLocalMyBatis.sessions(source),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source),
                new LineageStorageSettings(
                        settings.backend(), settings.schema(), settings.json(), tablePrefix),
                ownsDataSource,
                querySeconds,
                networkMillis);
    }

    private void initialize() {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                if (GAUSSDB.equals(backend)) {
                    statement.execute("CREATE SCHEMA IF NOT EXISTS " + quote(schema));
                }
                String blob = GAUSSDB.equals(backend) ? "BYTEA" : "BLOB";
                String timestamp = GAUSSDB.equals(backend) ? "TIMESTAMPTZ" : "TIMESTAMP";
                execute(
                        statement,
                        CREATE_TABLE_SQL
                                + table(SCHEMA_VERSION_KEY)
                                + " (version INTEGER PRIMARY KEY, created_at "
                                + timestamp
                                + " NOT NULL DEFAULT CURRENT_TIMESTAMP)",
                        CREATE_TABLE_SQL
                                + table(PAYLOADS_TABLE)
                                + " (key TEXT PRIMARY KEY, data "
                                + blob
                                + " NOT NULL)",
                        CREATE_TABLE_SQL
                                + table(DOCUMENTS_TABLE)
                                + " (id TEXT PRIMARY KEY,line TEXT NOT NULL,filename TEXT NOT NULL,hash TEXT NOT NULL,original_key TEXT NOT NULL REFERENCES "
                                + table(PAYLOADS_TABLE)
                                + "(key),normalized_key TEXT NOT NULL REFERENCES "
                                + table(PAYLOADS_TABLE)
                                + "(key),issues TEXT NOT NULL,updated_at "
                                + timestamp
                                + " NOT NULL DEFAULT CURRENT_TIMESTAMP,application TEXT,import_schema TEXT,identity_version INTEGER NOT NULL DEFAULT 1)",
                        CREATE_TABLE_SQL
                                + table(ENTITIES_TABLE)
                                + " (id TEXT PRIMARY KEY,type TEXT NOT NULL,parent_id TEXT REFERENCES "
                                + table(ENTITIES_TABLE)
                                + "(id),detail TEXT NOT NULL)",
                        CREATE_TABLE_SQL
                                + table(DERIVATIONS_TABLE)
                                + " (id TEXT PRIMARY KEY,document_id TEXT NOT NULL REFERENCES "
                                + table(DOCUMENTS_TABLE)
                                + "(id),ordinal INTEGER NOT NULL,target TEXT NOT NULL REFERENCES "
                                + table(ENTITIES_TABLE)
                                + "(id),detail TEXT NOT NULL,UNIQUE(document_id,ordinal))",
                        CREATE_TABLE_SQL
                                + table(RELATIONS_TABLE)
                                + " (id TEXT PRIMARY KEY,document_id TEXT NOT NULL REFERENCES "
                                + table(DOCUMENTS_TABLE)
                                + "(id),derivation_id TEXT NOT NULL REFERENCES "
                                + table(DERIVATIONS_TABLE)
                                + "(id),source TEXT NOT NULL REFERENCES "
                                + table(ENTITIES_TABLE)
                                + "(id),target TEXT NOT NULL REFERENCES "
                                + table(ENTITIES_TABLE)
                                + "(id),source_ordinal INTEGER NOT NULL,path TEXT,business_tag TEXT,detail TEXT NOT NULL,UNIQUE(derivation_id,source_ordinal))",
                        CREATE_TABLE_SQL
                                + table("issues")
                                + " (id TEXT PRIMARY KEY,code TEXT NOT NULL,severity TEXT NOT NULL,document_id TEXT,location TEXT,message TEXT NOT NULL,data TEXT NOT NULL)",
                        CREATE_TABLE_SQL
                                + table("fsis_table_mappings")
                                + " (source_table TEXT PRIMARY KEY,target_table TEXT NOT NULL,source_sheets TEXT NOT NULL)",
                        CREATE_TABLE_SQL
                                + table("catalog_releases")
                                + " (version BIGINT PRIMARY KEY,payload TEXT NOT NULL,summary TEXT NOT NULL,note TEXT,created_at "
                                + timestamp
                                + " NOT NULL,mapping_initialized_at "
                                + timestamp
                                + ")",
                        CREATE_TABLE_SQL
                                + table(DATA_STATE_TABLE)
                                + " (id INTEGER PRIMARY KEY,epoch TEXT NOT NULL,revision BIGINT NOT NULL,document_revision BIGINT NOT NULL,publication_id TEXT NOT NULL,catalog_version BIGINT NOT NULL DEFAULT 0)",
                        CREATE_TABLE_SQL
                                + table(WRITE_COORDINATION_TABLE)
                                + " (id INTEGER PRIMARY KEY,owner TEXT,fence BIGINT NOT NULL,lease_until BIGINT NOT NULL)",
                        CREATE_TABLE_SQL
                                + table("operation_publications")
                                + " (operation_id TEXT PRIMARY KEY,epoch TEXT NOT NULL,revision BIGINT NOT NULL,document_revision BIGINT NOT NULL,catalog_version BIGINT NOT NULL,publication_id TEXT NOT NULL,created_at "
                                + timestamp
                                + " NOT NULL DEFAULT CURRENT_TIMESTAMP)",
                        CREATE_TABLE_SQL
                                + table(SHARED_RECORD_LOCKS_TABLE)
                                + " (kind TEXT PRIMARY KEY,generation BIGINT NOT NULL)",
                        CREATE_TABLE_SQL
                                + table(SHARED_RECORDS_TABLE)
                                + " (kind TEXT NOT NULL,id TEXT NOT NULL,version BIGINT NOT NULL,payload TEXT NOT NULL,active INTEGER NOT NULL,reserved_bytes BIGINT NOT NULL,updated_at BIGINT NOT NULL,expires_at BIGINT NOT NULL,PRIMARY KEY(kind,id))",
                        CREATE_TABLE_SQL
                                + table("upload_contents")
                                + " (storage_key TEXT PRIMARY KEY,owner_kind TEXT NOT NULL,owner_id TEXT NOT NULL,content "
                                + blob
                                + " NOT NULL,created_at "
                                + timestamp
                                + " NOT NULL DEFAULT CURRENT_TIMESTAMP,FOREIGN KEY(owner_kind,owner_id) REFERENCES "
                                + table(SHARED_RECORDS_TABLE)
                                + "(kind,id) ON DELETE CASCADE)",
                        CREATE_INDEX_SQL
                                + quote(tablePrefix + "idx_upload_contents_owner")
                                + " ON "
                                + table("upload_contents")
                                + "(owner_kind,owner_id)");
                initializeHistory(statement, blob);
                initializeSchemaVersion(statement);
                String epoch = UUID.randomUUID().toString();
                statement.executeUpdate(
                        INSERT_INTO_SQL
                                + table(DATA_STATE_TABLE)
                                + "(id,epoch,revision,document_revision,publication_id) SELECT 1,'"
                                + epoch
                                + "',0,0,'"
                                + epoch
                                + "' WHERE NOT EXISTS (SELECT 1 FROM "
                                + table(DATA_STATE_TABLE)
                                + " WHERE id=1)");
                statement.executeUpdate(
                        INSERT_INTO_SQL
                                + table(WRITE_COORDINATION_TABLE)
                                + "(id,owner,fence,lease_until) SELECT 1,NULL,0,0 WHERE NOT EXISTS (SELECT 1 FROM "
                                + table(WRITE_COORDINATION_TABLE)
                                + " WHERE id=1)");
                for (String kind : List.of("jobs", "job-inputs", "uploads", "storage")) {
                    statement.executeUpdate(
                            INSERT_INTO_SQL
                                    + table(SHARED_RECORD_LOCKS_TABLE)
                                    + "(kind,generation) SELECT '"
                                    + kind
                                    + "',0 WHERE NOT EXISTS (SELECT 1 FROM "
                                    + table(SHARED_RECORD_LOCKS_TABLE)
                                    + " WHERE kind='"
                                    + kind
                                    + "')");
                }
                statement.execute(
                        CREATE_INDEX_SQL
                                + quote(tablePrefix + "idx_shared_records_active")
                                + " ON "
                                + table(SHARED_RECORDS_TABLE)
                                + "(kind,active,updated_at)");
                // 自引用外键缺少索引时，每删除一个节点都可能扫描全部实体。
                // 显式升级的数据库也需要补齐该索引。
                statement.execute(
                        CREATE_INDEX_SQL
                                + quote(tablePrefix + "idx_entities_parent_id")
                                + " ON "
                                + table(ENTITIES_TABLE)
                                + "(parent_id)");
                // 这些引用索引也用于 SQLite 测试或本地库中的有界读取。
                // PostgreSQL/openGauss 还依赖它们高效检查父记录的外键引用。
                for (String[] reference :
                        List.of(
                                new String[] {DOCUMENTS_TABLE, "original_key"},
                                new String[] {DOCUMENTS_TABLE, "normalized_key"},
                                new String[] {DERIVATIONS_TABLE, "target"},
                                new String[] {RELATIONS_TABLE, "document_id"},
                                new String[] {RELATIONS_TABLE, "source"},
                                new String[] {RELATIONS_TABLE, "target"})) {
                    statement.execute(
                            CREATE_INDEX_SQL
                                    + quote(
                                            tablePrefix
                                                    + "idx_"
                                                    + reference[0]
                                                    + "_"
                                                    + reference[1])
                                    + " ON "
                                    + table(reference[0])
                                    + "("
                                    + quote(reference[1])
                                    + ")");
                }
                connection.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (SQLException exception) {
            throw new LineageStorageException("Cannot initialize lineage storage", exception);
        }
    }

    private void initializeHistory(Statement statement, String blob) throws SQLException {
        execute(statement,
                CREATE_TABLE_SQL + table("import_batch") + " ( id text PRIMARY KEY, submitted bigint NOT NULL, actor text NOT NULL, status text NOT NULL, total integer NOT NULL, error text, application text, summary text )",
                CREATE_INDEX_SQL + quote(tablePrefix + "import_batch_order") + " ON " + table("import_batch") + "(submitted DESC,id)",
                CREATE_TABLE_SQL + table("import_original") + " (digest text PRIMARY KEY, content " + blob + " NOT NULL)",
                CREATE_TABLE_SQL + table("import_file") + " ( batch text NOT NULL, item integer NOT NULL, name text NOT NULL, size bigint NOT NULL, digest text NOT NULL, application text, scope text, original_schema text, action text, outcome text, doc text, corrected bigint, corrected_by text, PRIMARY KEY(batch,item) )",
                CREATE_INDEX_SQL + quote(tablePrefix + "import_file_doc") + " ON " + table("import_file") + "(doc)",
                CREATE_TABLE_SQL + table("import_move") + " ( job text, source text, name text, digest text, target text, actor text, target_application text, target_schema text, PRIMARY KEY(job,source) )");
    }

    private void initializeSchemaVersion(Statement statement) throws SQLException {
        int existingVersion = 0;
        try (ResultSet rows =
                statement.executeQuery("SELECT version FROM " + table(SCHEMA_VERSION_KEY))) {
            if (rows.next()) {
                existingVersion = rows.getInt(1);
                if (rows.next()) {
                    throw new LineageStorageException(
                            "Storage contains multiple schema versions");
                }
            }
        }
        try (ResultSet ignored =
                statement.executeQuery(
                        "SELECT normalized_key FROM "
                                + table(DOCUMENTS_TABLE)
                                + " WHERE 1=0")) {
            // Java V6 按键保存规范化文档正文；Python V6 使用 graph_data，迁移时需兼容这两种来源。
        } catch (SQLException incompatibleLayout) {
            throw new LineageStorageException(
                    "Existing database uses the Python V6 layout; create a new Java database "
                            + "and reimport the source JSON or offline intermediate results",
                    incompatibleLayout);
        }
        if (existingVersion != 0 && existingVersion != SCHEMA_VERSION) {
            throw new LineageStorageException(
                    "Storage migration is required before initialization; expected "
                            + SCHEMA_VERSION);
        }
        if (existingVersion == 0) {
            statement.executeUpdate(
                    INSERT_INTO_SQL
                            + table(SCHEMA_VERSION_KEY)
                            + "(version) VALUES ("
                            + SCHEMA_VERSION
                            + ")");
        }
    }

    private Connection connection() throws SQLException {
        Connection connection = dataSource.getConnection();
        if (SQLITE.equals(backend)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA busy_timeout = 10000");
            } catch (SQLException failure) {
                connection.close();
                throw failure;
            }
        }
        return connection;
    }

    private String table(String name) {
        return prefix + quote(tablePrefix + name);
    }

    private static String quote(String name) {
        return "\"" + name + "\"";
    }

    private void execute(Statement statement, String... sql) throws SQLException {
        for (String value : sql) {
            statement.execute(value);
        }
    }
}
