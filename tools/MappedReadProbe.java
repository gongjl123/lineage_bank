import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import org.springframework.jdbc.datasource.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Isolated, uniquely owned schema rehearsal; never writes to the configured business schema. */
public final class MappedReadProbe {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var config = json.readTree(System.in);
        var source = new DriverManagerDataSource(config.path("jdbc_url").asText(), config.path("username").asText(), config.path("password").asText());
        source.setDriverClassName("org.postgresql.Driver");
        String schema = "lineage_probe_" + UUID.randomUUID().toString().replace("-", "");
        var report = new LinkedHashMap<String, Object>();
        boolean owned = false;
        try {
            try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("CREATE SCHEMA \"" + schema + "\""); owned = true; }
            var repository = LineageLocalStorage.open(source, "gaussdb", schema, json, true, "lineage_", false);
            var tx = new DataSourceTransactionManager(source); tx.setEnforceReadOnly(true);
            var reader = new LineageReadRepositoryImpl(source, LineageLocalMyBatis.sessions(source), tx, "gaussdb", schema, "lineage_", new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
            try { reader.read(null, s -> s.mapped()); throw new AssertionError("Missing projection DDL was accepted"); }
            catch (com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException expected) { report.put("missing_ddl_rejected", true); }
            var ddl = Files.readString(Path.of("deploy", "映射查询投影V1.sql")) + "\n"
                    + Files.readString(Path.of("deploy", "查询投影V1升级V2.sql")) + "\n"
                    + Files.readString(Path.of("deploy", "查询投影V2升级V3.sql"));
            try (var c = source.getConnection(); var s = c.createStatement()) {
                s.execute("SET search_path TO \"" + schema + "\"");
                for (String sql : ddl.split(";")) if (!sql.isBlank()) s.execute(sql);
            }
            String a = ScopedReference.encode("APP", "DB.S.A::ID"), b = ScopedReference.encode("APP", "DB.S.B::ID"),
                    c = ScopedReference.encode("APP", "DB.S.C::ID");
            var document = new LineageDocumentDO("1.0", "probe", "probe.sql", List.of(
                    d(c, LineageSource.column(a, "p"), LineageSource.constant("1", "p")),
                    d(b, LineageSource.column(c, "p")),
                    d(c, LineageSource.column(ScopedReference.encode("APP", "DB.S.A::MISSING"), "p"))), Map.of("business_line", "east"));
            var raw = new LineageGraph(List.of(document), List.of());
            var stored = List.of(new LineageStoredDocumentDO("probe", "east", "probe.json", "hash", json.readTree("{}"), document, List.of(), Instant.now()));
            repository.replaceAll(stored, raw);
            var mapping = new TableNameMapper(Map.of(a.split("::")[0], b.split("::")[0]), Map.of(), "", "", "database", null);
            var metadata = new DqcMetadataCatalog(true, List.of(new DqcTable("1", "APP", "S", "B", "账户", "1", "Y")),
                    List.of(new DqcColumn("1", "1", "ID", "编号", "1")));
            var mapped = new MappedLineageGraph(raw, mapping, NameDictionary.empty(), metadata);
            repository.initializeCatalog(new CatalogBundle(mapping, NameDictionary.empty(), metadata));
            var lease = repository.acquireWrite("probe-publish", 120000);
            try { repository.publishQueryProjection(mapped, lease, repository.revision()); }
            finally { repository.releaseWrite(lease); }
            reader.read(repository.revision(), session -> {
                var documents=session.documents(new LineageDocumentQueryDO("east","","PROBE",0,1));
                if(documents.total()!=1 || documents.allTotal()!=1 || documents.items().size()!=1
                        || !"probe.sql".equals(documents.items().get(0).detail().get("script_name"))) throw new AssertionError("Document manifest differs");
                if(session.legacyDocumentCount()!=1 || session.documents(new LineageDocumentQueryDO("","","_%!",0,1)).total()!=0
                        || !session.documents(new LineageDocumentQueryDO("","","",100,1)).items().isEmpty()) throw new AssertionError("Document filters differ");
                equal(json,json.createObjectNode(),session.document("probe",true).detail().get("content"));
                equal(json,document,session.document("probe",false).detail().get("content"));
                report.put("document_queries","passed");
                var preparation=session.storedDocuments(List.of("probe","missing"));
                if(preparation.size()!=1 || !preparation.get(0).id().equals("probe")) throw new AssertionError("Selected preparation document differs");
                equal(json,document,preparation.get(0).normalized());
                for(var kind:LineageDocumentMatchDO.Kind.values()) {
                    if(session.documentMatches(new LineageDocumentMatchDO(kind,"east","folder\\PROBE.JSON","dir/PROBE.SQL","")).size()!=1)
                        throw new AssertionError("Preparation candidate differs");
                }
                if(!session.documentMatches(new LineageDocumentMatchDO(LineageDocumentMatchDO.Kind.LEGACY,"east","probe.json","other.sql","")).isEmpty())
                    throw new AssertionError("Legacy script isolation differs");
                for(String prefix:List.of("","std\nprobe\0hash")) {
                    String input=prefix.isEmpty()?"probe\0hash":prefix+"\nprobe\0hash";
                    if(!session.documentFingerprint(prefix).equals(com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(input)))
                        throw new AssertionError("Preparation token differs");
                }
                report.put("preparation_queries","passed");
                var view = session.mapped();
                for (var node : mapped.streamQueryNodes().toList()) {
                    String id = (String) node.get("id");
                    equal(json, mapped.node(id), view.nodes(List.of(id)).get(0).detail());
                }
                for (String q : List.of("", "账户", "编号", "%", "_", "MISSING")) {
                    var page = view.search(new LineageNodeSearchDO(q, "all", "", "", "all", "", "", "", "", "", List.of(), 0, 20));
                    var expected = mapped.search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(q, "all", "", "all", ""), 0, 20, "", null);
                    if (page.total() != ((Number) expected.get("total")).longValue()) throw new AssertionError("Search count differs");
                    equal(json, expected.get("items"), page.items().stream().map(LineageProjectionRecordDO::detail).toList());
                }
                var asset = view.search(new LineageNodeSearchDO("", "table", "", "S", "all", "", "", "APP", "A", "", List.of(), 0, 1));
                if (asset.total() != 1 || !asset.items().get(0).id().equals("table:" + b.split("::")[0])) throw new AssertionError("Alias asset differs");
                var filtered = view.search(new LineageNodeSearchDO("编号", "column", "DB.S", "S", "defined", "table:" + a.split("::")[0],
                        "east", "APP", "ID", "column:" + b, List.of(), 0, 1));
                if (filtered.total() != 1) throw new AssertionError("Combined filters differ");
                for (String root : List.of("table:" + a.split("::")[0], "column:" + a)) for (String direction : List.of("upstream", "downstream", "both")) {
                    var value = new LineageReadGraph(view, root.startsWith("column:")).subgraph(root, direction, 3, 20, true, 20, null);
                    value.put("lineage_view", "mapped"); value.put("scope", "explicit_sources_with_table_mapping"); value.put("mapping_rule", "table_mapping_and_same_name_field");
                    equal(json, mapped.subgraph(root, direction, 3, 20, true, 20, root.startsWith("column:")
                            ? (s,t,d) -> mapped.projectedGraph().valueEdge(s,t) : null), value);
                }
                report.put("related_fields", view.relatedFieldCount("table:" + a.split("::")[0]));
                report.put("nodes", mapped.streamQueryNodes().count()); report.put("edges", mapped.streamQueryEdges().count());
                for (String selected : List.of("raw","mapped")) {
                    var stats = session.records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.STATS,selected,"","","","","","",0,1));
                    equal(json,selected.equals("raw") ? raw.stats() : mapped.stats(),stats.items().get(0).detail());
                    for (String root : List.of("table:"+a.split("::")[0],"column:"+a)) for (String q : List.of("","target","source_display_name","%","_")) {
                        for (int offset : List.of(0,100)) for (var kind : List.of(LineageRecordQueryDO.Kind.EVIDENCE,LineageRecordQueryDO.Kind.DEFINITION)) {
                            var page = session.records(new LineageRecordQueryDO(kind,selected,root,"","",q,"","",offset,1));
                            var expected = kind == LineageRecordQueryDO.Kind.EVIDENCE
                                    ? selected.equals("raw") ? metadata.decorateResult(raw.evidence(root,"","",offset,1,q)) : mapped.evidence(root,"","",offset,1,q)
                                    : selected.equals("raw") ? metadata.decorateResult(raw.definitions(root,offset,1,q)) : mapped.definitions(root,offset,1,q);
                            equal(json,expected.get("items"),page.items().stream().map(LineageProjectionRecordDO::detail).toList());
                            if (page.total()!=((Number)expected.get("total")).longValue() || page.unfilteredTotal()!=((Number)expected.get("unfiltered_total")).longValue())
                                throw new AssertionError("Record pagination counts differ");
                        }
                    }
                    var issues = session.records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.ISSUE,selected,"","","","","cycle","warning",0,20));
                    if (issues.total() != (selected.equals("raw") ? raw.issues() : mapped.issues()).stream().filter(i->i.code().equals("CYCLE") && i.severity()==LineageIssue.Severity.WARNING).count())
                        throw new AssertionError("Issue filters differ");
                }
                report.put("record_queries","passed");
                return null;
            });
            try (var connection=source.getConnection();var statement=connection.createStatement()) {
                statement.executeUpdate("UPDATE \""+schema+"\".lineage_query_state SET format_version=1");
            }
            try {
                reader.read(null,s -> s.records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.STATS,"raw","","","","","","",0,1)));
                throw new AssertionError("Old record format was accepted");
            } catch (com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException expected) { report.put("old_format_rejected",true); }
            // Exercise the actual offline preparation entry point against this owned schema, too.
            var localConfig = config.deepCopy(); ((com.fasterxml.jackson.databind.node.ObjectNode) localConfig).put("schema", schema);
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                    "-Xmx256m", "-Dfile.encoding=UTF-8", "--class-path", System.getProperty("java.class.path"),
                    Path.of("tools", "PrepareQueryProjection.java").toString()).start();
            var output = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            var errors = java.util.concurrent.CompletableFuture.runAsync(() -> {
                try { process.getErrorStream().transferTo(java.io.OutputStream.nullOutputStream()); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            try (var input = process.getOutputStream()) { input.write(json.writeValueAsBytes(localConfig)); }
            if (!process.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) { process.destroyForcibly(); throw new AssertionError("Offline preparation timed out"); }
            errors.join();
            var preparation = output.join().lines().filter(line -> line.startsWith("{")).reduce((first,last) -> last).orElse("{}");
            if (process.exitValue() != 0 || !json.readTree(preparation).path("status").asText().equals("passed"))
                throw new AssertionError("Offline preparation failed");
            report.put("offline_preparation", "passed");
            report.put("status", "passed");
        } catch (Throwable failure) {
            report.put("status", "failed"); report.put("failure_type", failure.getClass().getName());
            Throwable cause = failure; while (cause.getCause() != null) cause = cause.getCause();
            report.put("root_failure_type", cause.getClass().getName());
            report.put("failed_at", Arrays.stream(cause.getStackTrace()).limit(4).map(StackTraceElement::toString).toList());
            if (cause instanceof java.sql.SQLException sql) {
                report.put("sql_state", sql.getSQLState());
                if (sql.getSQLState() != null && sql.getSQLState().startsWith("42")) report.put("sql_diagnostic", sql.getMessage());
            } else if (cause instanceof AssertionError) report.put("assertion", cause.getMessage());
        } finally {
            // Exact random schema, created successfully above, can contain only this rehearsal's objects.
            if (owned) try (var c = source.getConnection(); var s = c.createStatement()) {
                s.execute("DROP SCHEMA \"" + schema + "\" CASCADE"); report.put("temporary_schema_removed", true);
            } catch (Exception failure) {
                report.put("temporary_schema_removed", false); report.put("temporary_schema", schema); report.put("status", "cleanup_failed");
            }
        }
        report.put("business_schema_writes", false); report.put("isolated_schema_writes", owned);
        System.out.println(json.writeValueAsString(report));
        if (!"passed".equals(report.get("status"))) System.exit(1);
    }
    private static Derivation d(String target, LineageSource... sources) { return new Derivation(target, List.of(sources), Map.of(), Map.of()); }
    private static void equal(ObjectMapper json, Object expected, Object actual) {
        try {
            if (!json.readTree(json.writeValueAsBytes(expected)).equals(json.readTree(json.writeValueAsBytes(actual))))
                throw new AssertionError("Projection result differs");
        } catch (java.io.IOException failure) { throw new AssertionError("Cannot compare probe results", failure); }
    }
}
