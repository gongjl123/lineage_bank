import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.sqlite.SQLiteDataSource;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Invoked by check-memory-write.py against an isolated database copy only. */
public class MemoryWriteRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper CANONICAL = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final ConcurrentMap<String, Long> PEAKS = new ConcurrentHashMap<>();
    private static final List<Long> QUERY_NANOS = Collections.synchronizedList(new ArrayList<>());
    private static final ConcurrentMap<String, List<Long>> QUERY_BY_PHASE = new ConcurrentHashMap<>();
    private static volatile String phase = "startup";
    private static long started = System.nanoTime();

    @jdk.jfr.Name("lineage.MemoryPhase")
    @jdk.jfr.StackTrace(false)
    static final class MemoryPhase extends jdk.jfr.Event { public String phase; }

    private static void mark(String next) throws Exception {
        phase = next;
        MemoryPhase event = new MemoryPhase(); event.phase = next; event.commit();
        long gcMillis = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
        long gcCount = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, bean.getCollectionCount())).sum();
        System.out.println("METRIC " + JSON.writeValueAsString(Map.of("phase", next,
                "elapsed_ms", (System.nanoTime() - started) / 1_000_000L,
                "wall_time_ms", System.currentTimeMillis(),
                "main_cpu_ms", ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime()/1_000_000L,
                "process_cpu_ms", ((com.sun.management.OperatingSystemMXBean)
                        ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime()/1_000_000L,
                "gc_ms", gcMillis, "gc_count", gcCount,
                "heap_used", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())));
    }

    private static void verifyRollback(LineageServiceImpl store, SQLiteDataSource source, ImportFile update) throws Exception {
        var snapshot = store.snapshot();
        Map<String, Long> counts = counts(source);
        try (Connection connection = source.getConnection(); Statement sql = connection.createStatement();
             ResultSet rows = sql.executeQuery("SELECT id FROM relations ORDER BY rowid LIMIT 1 OFFSET 600")) {
            if (!rows.next()) throw new AssertionError("Need more than one batch of relationships");
            String id = rows.getString(1).replace("'", "''");
            try (Statement trigger = connection.createStatement()) {
                trigger.execute("CREATE TRIGGER fail_memory_test BEFORE INSERT ON relations WHEN NEW.id='" + id
                        + "' BEGIN SELECT RAISE(ABORT,'intentional late write failure'); END");
            }
        }
        try {
            try {
                store.importFiles(List.of(update), false);
                throw new AssertionError("Injected write failure was not reached");
            } catch (com.icbc.val.common.exception.LineageStorageException expected) {
                if (store.snapshot() != snapshot) throw new AssertionError("Failed write published a snapshot");
                if (!counts.equals(counts(source))) throw new AssertionError("Failed write left partial database rows");
                var first = snapshot.documents().values().stream()
                        .filter(item -> item.filename().equals(update.filename()) && item.line().equals(update.line().code()))
                        .findFirst().orElseThrow();
                try (Connection connection = source.getConnection(); PreparedStatement sql = connection.prepareStatement(
                        "SELECT p.data FROM documents d JOIN payloads p ON p.key=d.original_key WHERE d.id=?")) {
                    sql.setString(1, first.id());
                    try (ResultSet rows = sql.executeQuery()) {
                        if (!rows.next() || !first.original().equals(JSON.readTree(rows.getBytes(1)))) {
                            throw new AssertionError("Failed write changed original data");
                        }
                    }
                }
            }
        } finally {
            try (Connection connection = source.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP TRIGGER fail_memory_test");
            }
        }
    }

    private static Map<String, Long> counts(SQLiteDataSource source) throws Exception {
        Map<String, Long> result = new LinkedHashMap<>();
        try (Connection connection = source.getConnection(); Statement sql = connection.createStatement()) {
            for (String table : List.of("documents", "payloads", "entities", "derivations", "relations", "issues", "import_batches")) {
                try (ResultSet rows = sql.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    rows.next();
                    result.put(table, rows.getLong(1));
                }
            }
        }
        return result;
    }

    private static String digestRows(java.util.stream.Stream<Map<String, Object>> rows) throws Exception {
        java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
        TreeMap<String, String> byId = new TreeMap<>();
        try (rows) {
            var iterator = rows.iterator();
            while (iterator.hasNext()) {
                var row = iterator.next();
                String id = String.valueOf(row.get("id"));
                String digest = java.util.HexFormat.of().formatHex(hash.digest(CANONICAL.writeValueAsBytes(row)));
                if (byId.put(id, digest) != null) throw new AssertionError("Duplicate fingerprint row: " + id);
            }
        }
        hash.reset();
        for (var row : byId.entrySet()) {
            hash.update(row.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            hash.update((byte) 0);
            hash.update(row.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            hash.update((byte) 0);
        }
        return java.util.HexFormat.of().formatHex(hash.digest());
    }

    /** Runs after the timed/sampled workload; canonical keys avoid JVM Map iteration-order differences. */
    private static Map<String, String> fingerprints(LineageServiceImpl store) throws Exception {
        var snapshot = store.snapshot();
        var raw = snapshot.raw();
        var projected = snapshot.mapped().projectedGraph();
        Map<String, String> result = new LinkedHashMap<>();
        result.put("raw_entities", digestRows(raw.streamEntityRecordsForStorage()));
        result.put("raw_definitions", digestRows(raw.streamDerivationRecordsForStorage()));
        result.put("raw_relations", digestRows(raw.streamRelationRecordsForStorage()));
        result.put("mapped_entities", digestRows(projected.streamEntityRecordsForStorage()));
        result.put("mapped_definitions", digestRows(projected.streamDerivationRecordsForStorage()));
        result.put("mapped_relations", digestRows(projected.streamRelationRecordsForStorage()));
        result.put("mapped_node_metadata", digestRows(projected.streamEntityRecordsForStorage()
                .map(row -> snapshot.mapped().node(String.valueOf(row.get("id"))))));
        TreeSet<String> tables = new TreeSet<>();
        raw.streamDerivationRecordsForStorage().forEach(row -> {
            String target = String.valueOf(row.get("target"));
            tables.add("table:" + target.substring("column:".length(), target.lastIndexOf("::")));
        });
        List<Map<String, Object>> business = new ArrayList<>();
        for (String table : tables) {
            business.add(Map.of("id", table, "diagnostics", raw.business().diagnostics(table, 0, Integer.MAX_VALUE)));
        }
        result.put("raw_business_diagnostics", digestRows(business.stream()));
        return result;
    }

    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[0]).toAbsolutePath();
        Path database = run.resolve("test.sqlite3");
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + database);
        Thread meter = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                PEAKS.merge(phase, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), Math::max);
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        });
        meter.setDaemon(true);
        meter.start();
        List<ImportFile> files = new ArrayList<>();
        List<String> expectedIds = new ArrayList<>();
        Files.createDirectories(run.resolve("inputs"));
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT d.id,d.line,d.filename,p.data FROM documents d "
                     + "JOIN payloads p ON p.key=d.original_key ORDER BY d.id")) {
            while (rows.next()) {
                Path path = run.resolve("inputs/" + files.size() + ".json");
                Files.write(path, rows.getBytes(4));
                files.add(new ImportFile(BusinessLine.from(rows.getString(2)), rows.getString(3), null, path));
                expectedIds.add(rows.getString(1));
            }
        }
        if (files.isEmpty()) throw new IllegalArgumentException("A full populated database is required");
        LineageRepositoryImpl repository = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", "");
        LineageServiceImpl store = new LineageServiceImpl(repository,
                new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(),
                        new LineageSemanticValidator()), new DruidValueLineageDecider(),
                TableNameMapper.empty(), NameDictionary.empty());
        Map<String, Object> beforeRaw = store.snapshot().raw().stats();
        Map<String, Object> beforeMapped = store.snapshot().mapped().stats();
        mark("loaded");
        AtomicBoolean querying = new AtomicBoolean(true);
        AtomicInteger queries = new AtomicInteger();
        AtomicReference<Throwable> queryError = new AtomicReference<>();
        ExecutorService readers = Executors.newFixedThreadPool(2);
        for (int index = 0; index < 2; index++) readers.submit(() -> {
            try {
                while (querying.get()) {
                    var snapshot = store.snapshot();
                    String queryPhase = phase;
                    long queryStarted = System.nanoTime();
                    snapshot.mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO("", "column", "", "all", ""), 0, 50, "", null);
                    long elapsed = System.nanoTime()-queryStarted;
                    QUERY_NANOS.add(elapsed);
                    QUERY_BY_PHASE.computeIfAbsent(queryPhase,
                            ignored -> Collections.synchronizedList(new ArrayList<>())).add(elapsed);
                    queries.incrementAndGet();
                    Thread.sleep(250);
                }
            } catch (Throwable e) { queryError.set(e); }
        });
        try {
            ImportFile original = files.get(0);
            ObjectNode changed = (ObjectNode) JSON.readTree(original.readContent());
            changed.put("script_name", changed.path("script_name").asText() + ".memory-check");
            Path changedPath = run.resolve("changed.json");
            JSON.writeValue(changedPath.toFile(), changed);
            ImportFile update = new ImportFile(original.line(), original.filename(), null, changedPath);
            mark("update_one");
            var updated = store.importFiles(List.of(update), false);
            if (updated.updated() != 1) throw new AssertionError(updated);
            mark("restore_one");
            store.importFiles(List.of(original), false);
            mark("rollback_after_batches");
            verifyRollback(store, source, update);
            mark("delete_one");
            store.deleteDocuments(new LineageDocumentIds(List.of(expectedIds.get(0))));
            mark("add_one");
            store.importFiles(List.of(original), false);
            mark("unchanged_all");
            var unchanged = store.importFiles(files, false);
            if (unchanged.unchanged() != files.size() || unchanged.changed() != 0) {
                throw new AssertionError(unchanged);
            }
            mark("clear_all");
            store.deleteDocuments(new LineageDocumentIds(new ArrayList<>(store.snapshot().documents().keySet())));
            if (!store.snapshot().documents().isEmpty()) throw new AssertionError("Clear failed");
            mark("import_all");
            var imported = store.importFiles(files, false, progress -> {
                if (!progress.phase().equals("validating")) {
                    try { mark("import_all/" + progress.phase() + "/" + progress.message()); }
                    catch (Exception e) { throw new RuntimeException(e); }
                }
            });
            if (imported.added() != files.size()) throw new AssertionError(imported);
            mark("verify");
            if (!beforeRaw.equals(store.snapshot().raw().stats())) throw new AssertionError("Raw statistics changed");
            if (!beforeMapped.equals(store.snapshot().mapped().stats())) throw new AssertionError("Mapped statistics changed");
            for (int index = 0; index < files.size(); index++) {
                var retained = store.snapshot().documents().get(expectedIds.get(index));
                if (retained == null || !retained.original().equals(JSON.readTree(files.get(index).readContent()))) {
                    throw new AssertionError("Original/identity changed: " + expectedIds.get(index));
                }
            }
            if (queryError.get() != null) throw new AssertionError("Concurrent query failed", queryError.get());
            mark("complete");
            querying.set(false);
            readers.shutdown();
            readers.awaitTermination(30, TimeUnit.SECONDS);
            meter.interrupt();
            meter.join(1000);
            Map<String, String> contentFingerprints = fingerprints(store);
            Map<String, Object> queryLatency = new LinkedHashMap<>(latency(QUERY_NANOS));
            queryLatency.put("scope", "component mapped-column search, first 50 rows, two readers, fixed 250 ms sleep excluded; not HTTP or production P95/P99");
            Map<String, Object> phaseLatency = new TreeMap<>();
            QUERY_BY_PHASE.forEach((key, values) -> phaseLatency.put(key, latency(values)));
            JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("java-result.json").toFile(),
                    Map.of("verified", true, "documents", files.size(), "queries", queries.get(),
                            "raw_stats", beforeRaw, "mapped_stats", beforeMapped,
                            "graph_fingerprints", contentFingerprints, "heap_peaks", new TreeMap<>(PEAKS),
                            "query_latency", queryLatency, "query_latency_by_start_phase", phaseLatency));
        } finally {
            querying.set(false);
            readers.shutdown();
            readers.awaitTermination(30, TimeUnit.SECONDS);
            store.close();
            meter.interrupt();
        }
    }

    private static Map<String, Object> latency(List<Long> samples) {
        long[] values = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        if (values.length == 0) return Map.of("samples", 0);
        return Map.of("samples", values.length,
                "p50_ms", values[(values.length-1)/2]/1_000_000.0,
                "p95_ms", values[(int)Math.ceil(values.length*.95)-1]/1_000_000.0,
                "p99_ms", values[(int)Math.ceil(values.length*.99)-1]/1_000_000.0,
                "max_ms", values[values.length-1]/1_000_000.0);
    }
}
