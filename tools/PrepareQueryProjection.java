import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.validator.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** Explicit offline preparation; schema installation is separate. Credentials arrive only on stdin. */
public final class PrepareQueryProjection {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper().findAndRegisterModules();
        var config = json.readTree(System.in);
        String schema = config.path("schema").asText(), prefix = config.path("table_prefix").asText("lineage_");
        if (!schema.matches("[A-Za-z_][A-Za-z0-9_]*") || !prefix.matches("[A-Za-z_][A-Za-z0-9_]{0,19}"))
            throw new IllegalArgumentException("Invalid schema or table prefix");
        var report = new LinkedHashMap<String, Object>();
        boolean rebuildApplicationIds = config.path("rebuild_application_ids").asBoolean(false);
        boolean initializeEmpty = config.path("initialize_empty").asBoolean(false);
        var source = new DriverManagerDataSource(config.path("jdbc_url").asText(), config.path("username").asText(), config.path("password").asText());
        source.setDriverClassName("org.postgresql.Driver");
        String operation = UUID.randomUUID().toString();
        report.put("operation_id", operation);
        try {
            // Reject missing/incomplete DDL before loading the legacy graph for this one-time preparation.
            try (var c = source.getConnection(); var s = c.createStatement()) {
                for (var entry : Map.of("query_nodes", "id,type,parent_id,sort_key,search_terms,detail",
                        "query_edges", "id,level,source,target,value_edge,detail", "query_aliases", "id,canonical",
                        "query_records", "id,view_name,kind,ordinal,source,target,source_parent,target_parent,code,severity,search_text,detail,content_id",
                        "query_contents", "id,detail", "query_record_order", "id,ordinal",
                        "query_state", "id,format_version,epoch,revision,document_revision,catalog_version,publication_id").entrySet()) {
                    try (var ignored = s.executeQuery("SELECT " + entry.getValue() + " FROM \"" + schema + "\".\"" + prefix + entry.getKey() + "\" WHERE 1=0")) { }
                }
            }
            if (initializeEmpty) initializeEmptyStore(source, schema, prefix);
            report.put("initialized_empty_store", initializeEmpty);
            // Offline maintenance supplies its own session; it does not depend on local startup/schema helpers.
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:mybatis/mapper/Lineage*.xml"));
            var sessions = new SqlSessionTemplate(factory.getObject());
            var tx = new DataSourceTransactionManager(source); tx.setEnforceReadOnly(true);
            var repository = new LineageRepositoryImpl(source, sessions, tx, new com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings("gaussdb", schema, json,
                    prefix), false, 5, 10000);
            var jdbc = new JdbcTemplate(source);
            String qualified = "\"" + schema + "\".\"" + prefix;
            if (rebuildApplicationIds && jdbc.queryForObject("SELECT count(*) FROM " + qualified
                    + "shared_records\" WHERE kind IN ('jobs','uploads') AND active<>0", Long.class) != 0)
                throw new IllegalStateException("Finish upload/import tasks before rebuilding application identities");
            var store = new LineageServiceImpl(repository, new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator()),
                    new DruidValueLineageDecider(), TableNameMapper.empty(), NameDictionary.empty());
            try {
                var snapshot = store.snapshot();
                com.icbc.val.domain.model.lineage.DatabaseRevision preparedRevision;
                var lease = repository.acquireWrite(operation, 120000);
                try {
                    try {
                        if (rebuildApplicationIds) {
                            preparedRevision = new TransactionTemplate(tx).execute(status -> {
                                var revision = repository.applyChanges(List.of(), List.of(), snapshot.raw(),
                                        event -> {
                                            if (event.completed() == 0) System.out.println("PREPARING " + event.message());
                                        }, lease, snapshot.revision(), snapshot.mapped());
                                jdbc.update("DELETE FROM " + qualified + "fsis_table_mappings\"");
                                var mappings = snapshot.catalog().mapper();
                                jdbc.batchUpdate("INSERT INTO " + qualified + "fsis_table_mappings\""
                                        + "(source_table,target_table,source_sheets) VALUES (?,?,?)",
                                        new ArrayList<>(mappings.mappings().entrySet()), 500, (statement, entry) -> {
                                            statement.setString(1, entry.getKey()); statement.setString(2, entry.getValue());
                                            try { statement.setString(3, json.writeValueAsString(mappings.sheets(entry.getKey()))); }
                                            catch (java.io.IOException error) { throw new java.sql.SQLException(error); }
                                        });
                                return revision;
                            });
                        } else preparedRevision = repository.publishQueryProjection(snapshot.mapped(), lease, snapshot.revision());
                    }
                    catch (RuntimeException uncertain) {
                        preparedRevision = repository.committedRevision(operation);
                        if (preparedRevision == null) throw uncertain;
                    }
                    report.put("publication_committed", true);
                } finally { repository.releaseWrite(lease); }
                var reads = new LineageReadRepositoryImpl(source, sessions, tx, "gaussdb", schema, prefix, new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
                reads.read(preparedRevision, s -> {
                    var page = s.mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO("", "all", "", "", "all", "", "", "", "", "", List.of(), 0, 1));
                    if (page.total() != snapshot.mapped().streamQueryNodes().count()) throw new IllegalStateException("Projection count differs");
                    report.put("nodes", page.total()); return null;
                });
                report.put("revision", preparedRevision); report.put("status", "passed");
            } finally { store.close(); }
        } catch (Throwable failure) {
            report.put("status", "failed"); report.put("failure_type", failure.getClass().getName());
            Throwable cause = failure; while (cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof java.sql.SQLException sql) report.put("sql_state", sql.getSQLState());
        }
        report.put("rebuild_application_ids", rebuildApplicationIds);
        report.put("original_document_writes", false); report.put("schema_changes", false);
        System.out.println(json.writeValueAsString(report));
        if (!"passed".equals(report.get("status"))) System.exit(1);
    }

    /** Explicit first-install system rows only; never resets an existing installation. */
    private static void initializeEmptyStore(javax.sql.DataSource source, String schema, String prefix) throws Exception {
        String qualified = "\"" + schema + "\".\"" + prefix;
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(30);
                for (String name : List.of("schema_version", "payloads", "documents", "entities", "derivations",
                        "relations", "issues", "fsis_table_mappings", "catalog_releases", "data_state",
                        "write_coordination", "operation_publications", "shared_record_locks", "shared_records", "upload_contents",
                        "query_nodes", "query_edges", "query_aliases", "query_records", "query_contents", "query_record_order", "query_state")) {
                    try (var rows = statement.executeQuery("SELECT 1 FROM " + qualified + name + "\" LIMIT 1")) {
                        if (rows.next()) throw new IllegalStateException("First-install initialization requires empty lineage tables: " + name);
                    }
                }
                String epoch = UUID.randomUUID().toString();
                statement.executeUpdate("INSERT INTO " + qualified + "schema_version\"(version) VALUES (" + com.icbc.val.domain.model.lineage.repository.LineageRepository.SCHEMA_VERSION + ")");
                try (var insert = connection.prepareStatement("INSERT INTO " + qualified
                        + "data_state\"(id,epoch,revision,document_revision,publication_id,catalog_version) VALUES (1,?,0,0,?,0)")) {
                    insert.setString(1, epoch); insert.setString(2, epoch); insert.executeUpdate();
                }
                statement.executeUpdate("INSERT INTO " + qualified + "write_coordination\"(id,owner,fence,lease_until) VALUES (1,'',0,0)");
                try (var insert = connection.prepareStatement("INSERT INTO " + qualified + "shared_record_locks\"(kind,generation) VALUES (?,0)")) {
                    for (String kind : List.of("jobs", "job-inputs", "uploads", "storage")) {
                        insert.setString(1, kind); insert.executeUpdate();
                    }
                }
                connection.commit();
            } catch (Exception | Error failure) {
                connection.rollback(); throw failure;
            }
        }
    }
}
