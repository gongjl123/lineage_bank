import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.sqlite.SQLiteDataSource;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Full follower reload on a private DB. External publication is simulated by changing its document revision. */
public final class MemoryRefreshRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ConcurrentMap<String, Long> PEAKS = new ConcurrentHashMap<>();
    private static volatile String phase = "startup";
    private static final long STARTED = System.nanoTime();

    private static void mark(String next) throws Exception {
        phase = next;
        System.out.println("METRIC " + JSON.writeValueAsString(Map.of("phase", next,
                "elapsed_ms", (System.nanoTime()-STARTED)/1_000_000,
                "heap_used", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())));
    }

    private static long settledHeap() throws InterruptedException {
        for (int i=0; i<3; i++) { System.gc(); Thread.sleep(200); }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[0]);
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + run.resolve("test.sqlite3"));
        Thread meter = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                PEAKS.merge(phase, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), Math::max);
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        });
        meter.setDaemon(true); meter.start();
        AtomicBoolean querying = new AtomicBoolean(true);
        AtomicInteger queries = new AtomicInteger();
        AtomicReference<Throwable> queryError = new AtomicReference<>();
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try (LineageServiceImpl store = new LineageServiceImpl(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", ""),
                new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator()),
                new DruidValueLineageDecider(), TableNameMapper.empty(), NameDictionary.empty())) {
            LineageSnapshot old = store.pinSnapshot();
            WeakReference<LineageSnapshot> oldReference = new WeakReference<>(old);
            var previousVersion = old.revision();
            var previousRaw = old.raw().stats();
            var previousMapped = old.mapped().stats();
            long initialHeap = settledHeap();
            mark("loaded");
            for (int i=0; i<2; i++) readers.submit(() -> {
                try {
                    while (querying.get()) {
                        store.pinSnapshot();
                        try {
                            store.snapshot().mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO("", "column", "", "all", ""), 0, 50, "", null);
                            queries.incrementAndGet();
                            Thread.sleep(100);
                        } finally { store.unpinSnapshot(); }
                    }
                } catch (Throwable e) { queryError.set(e); }
            });
            // No application writer is run here. Keep all payloads unchanged, publish a fresh
            // document revision solely to force the follower to load/build a second complete snapshot.
            try (var connection = source.getConnection(); var sql = connection.createStatement()) {
                if (sql.executeUpdate("UPDATE data_state SET revision=revision+1,document_revision=document_revision+1,"
                        + "publication_id='refresh-rehearsal-" + UUID.randomUUID() + "' WHERE id=1") != 1) {
                    throw new AssertionError("Missing private data state");
                }
            }
            mark("refresh_with_old_request");
            if (!store.refreshIfChanged()) throw new AssertionError("Follower did not refresh");
            if (store.snapshot() != old) throw new AssertionError("Pinned request changed publication");
            if (!store.snapshot().revision().equals(previousVersion)) throw new AssertionError("Pinned revision changed");
            store.unpinSnapshot();
            LineageSnapshot current = store.snapshot();
            if (current == old || current.revision().documentRevision() != previousVersion.documentRevision()+1) {
                throw new AssertionError("New snapshot was not published");
            }
            if (!previousRaw.equals(current.raw().stats()) || !previousMapped.equals(current.mapped().stats())) {
                throw new AssertionError("Reload changed graph results");
            }
            mark("both_snapshots_retained");
            long bothHeap = settledHeap();
            // Model a long request still owning the entire old publication through the reload.
            Reference.reachabilityFence(old);
            old = null;
            querying.set(false); readers.shutdown(); readers.awaitTermination(30, TimeUnit.SECONDS);
            if (queryError.get() != null) throw new AssertionError("Concurrent reader failed", queryError.get());
            mark("old_requests_released");
            long releasedHeap = settledHeap();
            boolean oldCollected = oldReference.get() == null;
            if (!oldCollected) throw new AssertionError("Old snapshot is still strongly retained after all requests completed");
            mark("complete");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("verified", true); result.put("documents", current.documents().size());
            result.put("queries", queries.get()); result.put("raw_stats", previousRaw); result.put("mapped_stats", previousMapped);
            result.put("heap_peaks", new TreeMap<>(PEAKS)); result.put("initial_settled_heap", initialHeap);
            result.put("old_and_new_settled_heap", bothHeap); result.put("released_settled_heap", releasedHeap);
            result.put("old_snapshot_collected", oldCollected);
            result.put("scope", "one full follower JVM, two read threads and a long pinned request; external publication simulated by advancing the private DB document revision with unchanged payloads; not a real second writer or database failover");
            JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("java-result.json").toFile(), result);
        } finally {
            querying.set(false); readers.shutdownNow(); readers.awaitTermination(10, TimeUnit.SECONDS); meter.interrupt();
        }
    }
}
