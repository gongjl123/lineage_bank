import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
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
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Measures Java data reachable from ordered roots, not dominator/retained size or native memory. */
public final class GraphFootprintProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<Class<?>, List<Field>> FIELDS = new HashMap<>();

    private static List<Field> fields(Class<?> type) {
        return FIELDS.computeIfAbsent(type, key -> {
            List<Field> result = new ArrayList<>();
            for (Class<?> current = key; current != null; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()) {
                        if (!field.trySetAccessible()) throw new IllegalStateException("Cannot inspect " + field);
                        result.add(field);
                    }
                }
            }
            return result;
        });
    }

    private static Map<String, Object> measure(String name, Object root, Set<Object> seen) throws Exception {
        long bytes = 0, objects = 0;
        Map<String, long[]> classes = new HashMap<>();
        ArrayDeque<Object> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            Object value = pending.pop();
            if (!seen.add(value)) continue;
            // These lead into global JVM/runtime structures rather than snapshot-owned data.
            if (value instanceof Class<?> || value instanceof ClassLoader || value instanceof Thread
                    || value instanceof Module || value instanceof Reference<?>) continue;
            Class<?> type = value.getClass();
            long size = GraphFootprintAgent.instrumentation.getObjectSize(value);
            bytes += size;
            objects++;
            long[] tally = classes.computeIfAbsent(type.getName(), key -> new long[2]);
            tally[0]++; tally[1] += size;
            if (type.isArray()) {
                if (!type.getComponentType().isPrimitive()) {
                    for (Object child : (Object[]) value) if (child != null) pending.push(child);
                }
            } else {
                for (Field field : fields(type)) {
                    Object child = field.get(value);
                    if (child != null) pending.push(child);
                }
            }
        }
        List<Map<String, Object>> top = classes.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[1]).reversed())
                .map(e -> Map.<String, Object>of("class", e.getKey(), "objects", e.getValue()[0], "bytes", e.getValue()[1])).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("root", name); result.put("new_reachable_bytes", bytes); result.put("new_reachable_objects", objects);
        result.put("classes", top);
        System.out.println("ROOT " + name + " bytes=" + bytes + " objects=" + objects);
        return result;
    }

    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[0]).toAbsolutePath();
        AtomicLong peak = new AtomicLong();
        Thread meter = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                peak.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), Math::max);
                try { Thread.sleep(100); } catch (InterruptedException exception) { return; }
            }
        });
        meter.setDaemon(true); meter.start();
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + run.resolve("test.sqlite3"));
        long started = System.nanoTime();
        var decider = new DruidValueLineageDecider();
        try (var store = new LineageServiceImpl(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", ""),
                new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator()),
                decider, TableNameMapper.empty(), NameDictionary.empty())) {
            long loadMillis = (System.nanoTime() - started) / 1_000_000;
            meter.interrupt();
            for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(200); }
            long settledHeap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
            var snapshot = store.snapshot();
            var seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            List<Map<String, Object>> roots = new ArrayList<>();
            roots.add(measure("documents", snapshot.documents(), seen));
            roots.add(measure("catalog", snapshot.catalog(), seen));
            roots.add(measure("sql_decider_and_cache", decider, seen));
            roots.add(measure("raw_graph_additional", snapshot.raw(), seen));
            roots.add(measure("mapped_graph_additional", snapshot.mapped(), seen));
            long reachable = roots.stream().mapToLong(item -> ((Number) item.get("new_reachable_bytes")).longValue()).sum();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("verified", true); result.put("documents", snapshot.documents().size());
            result.put("load_ms", loadMillis); result.put("load_heap_peak", peak.get()); result.put("settled_heap", settledHeap);
            result.put("ordered_roots_reachable_bytes", reachable); result.put("roots", roots);
            result.put("raw_stats", snapshot.raw().stats()); result.put("mapped_stats", snapshot.mapped().stats());
            result.put("scope", "cold full snapshot; ordered roots count each object once; documents/catalog/cache before graphs; includes shallow object sizes and backing arrays; excludes static/global JVM data, weak referents and native memory; not dominator retained size; instrumentation traversal excluded from load peak");
            JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("java-result.json").toFile(), result);
            System.out.println("RESULT=" + run.resolve("java-result.json"));
        } finally { meter.interrupt(); }
    }
}
