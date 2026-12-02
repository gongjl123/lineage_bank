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
import org.postgresql.ds.PGSimpleDataSource;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Fixed-data read-only query measurements on the actual openGauss test namespace. */
public final class GaussDbSearchRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper CANONICAL = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static volatile Object blackhole;
    @jdk.jfr.Name("lineage.SearchPhase") @jdk.jfr.StackTrace(false)
    static final class Phase extends jdk.jfr.Event { public String phase; }
    private static void phase(String name) { Phase p = new Phase(); p.phase=name; p.commit(); System.out.println("PHASE="+name); }
    private static Map<String,Object> search(LineageSnapshot snapshot,String view,String query) {
        return view.equals("raw") ? snapshot.raw().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(query,"column","","all",""),0,50,"",null)
                : snapshot.mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(query,"column","","all",""),0,50,"",null);
    }
    private static String hash(Object value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CANONICAL.writeValueAsBytes(value)));
    }
    private static long settledHeap() throws Exception {
        for(int i=0;i<3;i++){System.gc();Thread.sleep(150);}
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
    public static void main(String[] args) throws Exception {
        var config=JSON.readTree(System.in);Path output=Path.of(args[0]);int count=Integer.parseInt(args[1]);
        PGSimpleDataSource source=new PGSimpleDataSource();source.setURL(config.path("jdbc_url").asText());
        source.setUser(config.path("username").asText());source.setPassword(config.path("password").asText());
        source.setReadOnly(true);source.setReadOnlyMode("always");source.setConnectTimeout(5);
        var repository=com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source,"gaussdb",config.path("schema").asText(),JSON,false,"lineage_",false);
        phase("load");
        try(LineageServiceImpl store=new LineageServiceImpl(repository,new LineageDocumentConverter(new LineageJsonParser(),
                new LineageSchemaValidator(),new LineageSemanticValidator()),new DruidValueLineageDecider(),
                TableNameMapper.empty(),NameDictionary.empty())) {
            var snapshot=store.snapshot();if(snapshot.documents().size()!=1556)throw new AssertionError("Expected fixed corpus");
            Map<String,Object> result=new LinkedHashMap<>();result.put("documents",1556);
            result.put("raw_stats",snapshot.raw().stats());result.put("mapped_stats",snapshot.mapped().stats());
            result.put("revision",snapshot.revision());
            phase("settled-heap");result.put("settled_heap_bytes",settledHeap());
            phase("compatibility");
            var cases=SearchRehearsal.class.getDeclaredMethod("cases",LineageSnapshot.class);cases.setAccessible(true);
            var fingerprints=SearchRehearsal.class.getDeclaredMethod("fingerprints",LineageSnapshot.class,List.class);fingerprints.setAccessible(true);
            result.put("compatibility",fingerprints.invoke(null,snapshot,cases.invoke(null,snapshot)));
            var threads=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
            threads.setThreadAllocatedMemoryEnabled(true);long tid=Thread.currentThread().getId();
            Map<String,Object> measurements=new LinkedHashMap<>();
            for(String view:List.of("raw","mapped"))for(String query:List.of("","ID","账户")) {
                String label=view+":"+(query.isEmpty()?"empty":query.equals("ID")?"english":"chinese");
                phase("warmup:"+label);for(int i=0;i<4;i++)blackhole=search(snapshot,view,query);
                phase("measure:"+label);long[] elapsed=new long[count];
                long cpu=threads.getCurrentThreadCpuTime(),allocated=threads.getThreadAllocatedBytes(tid);
                for(int i=0;i<count;i++){long started=System.nanoTime();blackhole=search(snapshot,view,query);elapsed[i]=System.nanoTime()-started;}
                cpu=threads.getCurrentThreadCpuTime()-cpu;allocated=threads.getThreadAllocatedBytes(tid)-allocated;
                Arrays.sort(elapsed);var values=new LinkedHashMap<String,Object>();
                values.put("samples",count);values.put("p50_ms",elapsed[(count-1)/2]/1e6);
                values.put("p95_ms",elapsed[(int)Math.ceil(count*.95)-1]/1e6);values.put("p99_ms",elapsed[(int)Math.ceil(count*.99)-1]/1e6);
                values.put("thread_cpu_ms",cpu/1e6);values.put("allocated_bytes_per_query",allocated/(double)count);
                values.put("result_sha256",hash(search(snapshot,view,query)));measurements.put(label,values);
                System.out.println("MEASURED="+label);
            }
            result.put("measurements",measurements);phase("graph-fingerprints");
            var graph=MemoryWriteRehearsal.class.getDeclaredMethod("fingerprints",LineageServiceImpl.class);graph.setAccessible(true);
            result.put("graph_fingerprints",graph.invoke(null,store));result.put("database_writes_performed",false);
            result.put("verified",true);phase("complete");
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(),result);
        }
    }
}
