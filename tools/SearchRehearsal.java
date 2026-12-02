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
import com.fasterxml.jackson.databind.SerializationFeature;
import org.sqlite.SQLiteDataSource;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Cross-version search compatibility and fixed-count component latency on a private database. */
public final class SearchRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper CANONICAL = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final long STARTED = System.nanoTime();
    private static volatile Object blackhole;

    @jdk.jfr.Name("lineage.MemoryPhase") @jdk.jfr.StackTrace(false)
    static final class Phase extends jdk.jfr.Event { public String phase; }

    public record SearchCase(String view, String query, String kind, String namespace, String status,
                             String parent, int offset, int limit, String line, Set<String> visible) { }

    private static void mark(String phase) throws Exception {
        Phase event = new Phase(); event.phase = phase; event.commit();
        System.out.println("METRIC " + JSON.writeValueAsString(Map.of("phase", phase,
                "elapsed_ms", (System.nanoTime()-STARTED)/1_000_000,
                "heap_used", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())));
    }

    private static Map<String,Object> search(LineageSnapshot snapshot, SearchCase c) {
        return c.view().equals("raw")
                ? snapshot.raw().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(c.query(), c.kind(), c.namespace(), c.status(), c.parent()),
                    c.offset(), c.limit(), c.line(), c.visible())
                : snapshot.mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(c.query(), c.kind(), c.namespace(), c.status(), c.parent()),
                    c.offset(), c.limit(), c.line(), c.visible());
    }

    private static List<SearchCase> cases(LineageSnapshot snapshot) {
        String target = String.valueOf(snapshot.raw().streamDerivationRecordsForStorage().findFirst().orElseThrow().get("target"));
        Map<String,Object> node = snapshot.raw().node(target);
        String parent = String.valueOf(node.get("parent_id"));
        String namespace = String.valueOf(node.get("namespace"));
        String qualified = String.valueOf(node.get("qualified_name"));
        List<SearchCase> cases = new ArrayList<>();
        for (String view : List.of("raw", "mapped")) {
            int columns = ((Number)(view.equals("raw") ? snapshot.raw().stats() : snapshot.mapped().stats()).get("columns")).intValue();
            cases.add(new SearchCase(view,"","column","","all","",0,50,"",null));
            cases.add(new SearchCase(view,"","column","","all","",3,7,"",null));
            cases.add(new SearchCase(view,"","column","","all","",Math.max(0,columns-3),5,"",null));
            cases.add(new SearchCase(view,"","column","","all","",0,0,"",null));
            cases.add(new SearchCase(view,"","column","","all","",-2,3,"",null));
            cases.add(new SearchCase(view,"","column","","all","",0,-1,"",null));
            cases.add(new SearchCase(view,"","column","","all","",Integer.MAX_VALUE,Integer.MAX_VALUE,"",null));
            cases.add(new SearchCase(view,qualified,"column","","all","",0,20,"",null));
            cases.add(new SearchCase(view,"账户","column","","all","",0,20,"",null));
            cases.add(new SearchCase(view," ","column","","all","",0,5,"",null));
            cases.add(new SearchCase(view,"","table","","all","",0,10,"",null));
            cases.add(new SearchCase(view,"","constant","","all","",0,10,"",null));
            cases.add(new SearchCase(view,"","column",namespace,"all","",0,10,"",null));
            cases.add(new SearchCase(view,"","column","","defined","",0,10,"",null));
            cases.add(new SearchCase(view,"","column","","external","",0,10,"",null));
            cases.add(new SearchCase(view,"","column","","all",parent,0,10,"",null));
            cases.add(new SearchCase(view,"","column","","all","",0,10,"",Set.of(target)));
            cases.add(new SearchCase(view,"","column","","all","",0,10,"",Set.of()));
            cases.add(new SearchCase(view,"","column","","all","",0,10,"east",null));
            cases.add(new SearchCase(view,"","column","","all","",0,10,"ybt",null));
            cases.add(new SearchCase(view,"","column","","all","table:DOES_NOT_EXIST",0,10,"",null));
            cases.add(new SearchCase(view,null,null,null,null,null,0,5,null,null));
        }
        return cases;
    }

    private static Map<String,String> fingerprints(LineageSnapshot snapshot, List<SearchCase> cases) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        Map<String,String> result = new LinkedHashMap<>();
        for (int i=0;i<cases.size();i++) {
            SearchCase c = cases.get(i);
            Object payload;
            try { payload = search(snapshot,c); }
            catch (IllegalArgumentException error) {
                payload = Map.of("error",error.getClass().getName(),"message",String.valueOf(error.getMessage()));
            }
            result.put(String.format(Locale.ROOT,"%02d-%s",i,c.view()),
                    HexFormat.of().formatHex(digest.digest(CANONICAL.writeValueAsBytes(payload))));
        }
        return result;
    }

    private static long settledHeap() throws Exception {
        for (int i=0;i<3;i++) { System.gc(); Thread.sleep(150); }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static Map<String,Object> measure(LineageSnapshot snapshot, String view) throws Exception {
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!threads.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counter unavailable");
        threads.setThreadAllocatedMemoryEnabled(true);
        int count = 120;
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        List<Future<long[][]>> futures = new ArrayList<>();
        SearchCase c = new SearchCase(view,"","column","","all","",0,50,"",null);
        try {
            for (int t=0;t<2;t++) futures.add(executor.submit(() -> {
                long[] elapsed = new long[count];
                ready.countDown(); start.await();
                long id = Thread.currentThread().getId();
                long cpu = threads.getCurrentThreadCpuTime();
                long allocated = threads.getThreadAllocatedBytes(id);
                for (int i=0;i<count;i++) {
                    long before = System.nanoTime();
                    blackhole = search(snapshot,c);
                    elapsed[i] = System.nanoTime()-before;
                }
                return new long[][]{elapsed,new long[]{threads.getCurrentThreadCpuTime()-cpu,
                        threads.getThreadAllocatedBytes(id)-allocated}};
            }));
            ready.await(); long before=System.nanoTime(); start.countDown();
            long[] values=new long[count*2]; long cpu=0,allocated=0;
            for(int i=0;i<2;i++) {
                long[][] measurements=futures.get(i).get();
                System.arraycopy(measurements[0],0,values,i*count,count);
                cpu+=measurements[1][0];allocated+=measurements[1][1];
            }
            long wall=System.nanoTime()-before;
            Arrays.sort(values);
            return Map.of("samples",values.length,"threads",2,"p50_ms",values[(values.length-1)/2]/1_000_000.0,
                    "p95_ms",values[(int)Math.ceil(values.length*.95)-1]/1_000_000.0,
                    "p99_ms",values[(int)Math.ceil(values.length*.99)-1]/1_000_000.0,
                    "wall_ms",wall/1_000_000.0,"thread_cpu_ms",cpu/1_000_000.0,
                    "allocated_bytes",allocated,"allocated_bytes_per_query",allocated/(double)values.length);
        } finally {
            start.countDown(); executor.shutdownNow(); executor.awaitTermination(30,TimeUnit.SECONDS);
        }
    }

    public static void main(String[] args) throws Exception {
        Path run=Path.of(args[0]);
        SQLiteDataSource source=new SQLiteDataSource(); source.setUrl("jdbc:sqlite:"+run.resolve("test.sqlite3"));
        try (LineageServiceImpl store=new LineageServiceImpl(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source,"sqlite",""),
                new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator()),
                new DruidValueLineageDecider(),TableNameMapper.empty(),NameDictionary.empty())) {
            LineageSnapshot snapshot=store.snapshot(); mark("loaded");
            List<SearchCase> cases=cases(snapshot); mark("query-matrix");
            Map<String,String> fingerprints=fingerprints(snapshot,cases);
            mark("warmup");
            for(String view:List.of("mapped","raw")) for(int i=0;i<20;i++)
                blackhole=search(snapshot,new SearchCase(view,"","column","","all","",0,50,"",null));
            long settledBefore=settledHeap();
            Map<String,Object> measures=new LinkedHashMap<>();
            mark("mapped-queries"); measures.put("mapped",measure(snapshot,"mapped"));
            mark("raw-queries"); measures.put("raw",measure(snapshot,"raw"));
            long settledAfter=settledHeap(); mark("complete");
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("verified",true); result.put("documents",snapshot.documents().size());
            result.put("raw_stats",snapshot.raw().stats()); result.put("mapped_stats",snapshot.mapped().stats());
            result.put("query_cases",cases); result.put("query_fingerprints",fingerprints); result.put("measurements",measures);
            result.put("settled_heap_before",settledBefore); result.put("settled_heap_after",settledAfter);
            result.put("scope","Private full-data snapshot; two query threads, 120 fixed queries each per view, no writes or HTTP; warmup and content fingerprints excluded from latency; allocation counters cover measured reader threads only");
            JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("java-result.json").toFile(),result);
        }
    }
}
