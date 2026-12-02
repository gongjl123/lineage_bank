import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.sqlite.SQLiteDataSource;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Isolated lifecycle verification. Forced GC belongs only to this probe, never to the service. */
public final class SnapshotRetentionProbe {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(run);
        Path database = run.resolve("retention.sqlite3");
        if (Files.exists(database)) throw new IllegalArgumentException("Probe requires a new, private database");
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + database);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CompletableFuture<Map<String, WeakReference<?>>> references = new CompletableFuture<>();
        Thread reader = null;
        try (LineageServiceImpl writer = store(source)) {
            List<ImportFile> inputs = new ArrayList<>();
            for (int index = 0; index < 250; index++) inputs.add(file("d" + index));
            writer.importFiles(inputs, false);
            inputs.clear();
            try (LineageServiceImpl follower = store(source)) {
                reader = new Thread(() -> {
                    LineageSnapshot pinned = follower.pinSnapshot();
                    try {
                        references.complete(Map.of("snapshot", new WeakReference<>(pinned),
                                "raw", new WeakReference<>(pinned.raw()), "mapped", new WeakReference<>(pinned.mapped()),
                                "removed_document", new WeakReference<>(pinned.documents().get("east:d0"))));
                        if (!release.await(60, TimeUnit.SECONDS)) throw new AssertionError("Writer timed out");
                        if (follower.snapshot() != pinned || pinned.documents().size() != 250)
                            throw new AssertionError("Long request mixed publications");
                        pinned.mapped().node("column:S.T_D0::C0");
                    } catch (Throwable error) { failure.set(error); }
                    finally { follower.unpinSnapshot(); Reference.reachabilityFence(pinned); }
                }, "isolated-long-read");
                reader.start();
                Map<String, WeakReference<?>> old = references.get(30, TimeUnit.SECONDS);
                LineageStoredDocumentDO kept = follower.snapshot().documents().get("east:d1");
                long initialHeap = settledHeap();

                writer.importFiles(List.of(file("new1")), false);
                check(follower.refreshIfChanged(), "First publication was not refreshed");
                writer.deleteDocuments(new LineageDocumentIds(List.of("east:d0")));
                check(follower.refreshIfChanged(), "Deletion was not refreshed");
                writer.importFiles(List.of(file("new2")), false);
                check(follower.refreshIfChanged(), "Third publication was not refreshed");
                check(follower.snapshot().documents().get("east:d1") == kept, "Unchanged document was reloaded");
                check(!follower.snapshot().documents().containsKey("east:d0"), "Deleted document remained active");
                check(writer.snapshot().raw().stats().equals(follower.snapshot().raw().stats()), "Raw graphs differ");
                check(writer.snapshot().mapped().stats().equals(follower.snapshot().mapped().stats()), "Mapped graphs differ");
                long retainedHeap = settledHeap();
                check(old.values().stream().allMatch(ref -> ref.get() != null), "Active request lost its snapshot");
                release.countDown();
                reader.join(10000);
                check(!reader.isAlive(), "Reader did not finish");
                if (failure.get() != null) throw new AssertionError("Reader failed", failure.get());
                for (int attempt = 0; attempt < 10 && old.values().stream().anyMatch(ref -> ref.get() != null); attempt++)
                    settledHeap();
                Map<String, Boolean> collected = new TreeMap<>();
                old.forEach((name, ref) -> collected.put(name, ref.get() == null));
                check(collected.values().stream().allMatch(Boolean::booleanValue), "Old objects retained: " + collected);
                long releasedHeap = settledHeap();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("verified", true);
                result.put("initial_documents", 250);
                result.put("final_documents", follower.snapshot().documents().size());
                result.put("publications_during_long_read", 3);
                result.put("unchanged_document_reused", true);
                result.put("collected_after_request", collected);
                result.put("initial_settled_heap_bytes", initialHeap);
                result.put("long_read_settled_heap_bytes", retainedHeap);
                result.put("released_settled_heap_bytes", releasedHeap);
                result.put("scope", "Two service instances in one isolated JVM, synthetic SQLite data; lifecycle checks, not full-data capacity or Docker acceptance");
                JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("result.json").toFile(), result);
                System.out.println(JSON.writeValueAsString(result));
            }
        } finally {
            release.countDown();
            if (reader != null) { reader.interrupt(); reader.join(10000); }
        }
    }

    private static LineageServiceImpl store(SQLiteDataSource source) {
        return new LineageServiceImpl(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", ""),
                new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator()),
                new DruidValueLineageDecider(), TableNameMapper.empty(), NameDictionary.empty());
    }

    private static ImportFile file(String id) throws Exception {
        List<Map<String, Object>> definitions = new ArrayList<>();
        for (int index = 0; index < 8; index++) definitions.add(Map.of("target", "S.T_" + id.toUpperCase(Locale.ROOT) + "::C" + index,
                "sources", List.of(Map.of("kind", "column", "ref", "S.INPUT::C" + index, "path", "p")),
                "transform_logic", Map.of("p", Map.of("expression", "S.INPUT.C" + index))));
        return new ImportFile(BusinessLine.EAST, id + ".json", JSON.writeValueAsString(Map.of(
                "schema_version", "1.0", "dataset_id", id, "script_name", "probe.sql", "derivations", definitions)));
    }

    private static long settledHeap() throws InterruptedException {
        System.gc(); Thread.sleep(150);
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
