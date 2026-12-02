import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageQueryServiceImpl;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.jdbc.datasource.*;

/** Identical component workload for the preserved JAR and the opt-in workspace engine. */
public final class FullSnapshotImportRehearsal {
    private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    private static final AtomicLong HEAP=new AtomicLong();
    private static final AtomicBoolean RUNNING=new AtomicBoolean(true);
    private static void metric(String phase) throws Exception {
        long used=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();HEAP.accumulateAndGet(used,Math::max);
        System.out.println("METRIC "+JSON.writeValueAsString(Map.of("phase",phase,"heapUsed",used,"heapPeak",HEAP.get(),"timeMillis",System.currentTimeMillis())));
        System.out.flush();
    }
    public static void main(String[] args)throws Exception {
        Path run=Path.of(args[0]).toAbsolutePath();String engine=args[1],workload=args[2];
        var manifest=JSON.readTree(Files.readString(Path.of(args[3])));Path fixture=Path.of(args[3]).toAbsolutePath().getParent();
        int expected=manifest.path("documents").size();
        var sampler=Executors.newSingleThreadScheduledExecutor(task->{Thread thread=new Thread(task,"heap-sampler");thread.setDaemon(true);return thread;});
        sampler.scheduleAtFixedRate(()->HEAP.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max),0,20,TimeUnit.MILLISECONDS);
        var source=new DriverManagerDataSource("jdbc:sqlite:"+run.resolve("test.sqlite3"));source.setDriverClassName("org.sqlite.JDBC");
        try(var connection=source.getConnection();var statement=connection.createStatement()){statement.execute("PRAGMA journal_mode=WAL");}
        var repository=LineageLocalStorage.open(source,"sqlite","",JSON,false,"lineage_",false);
        var reads=new LineageReadRepositoryImpl(source,LineageLocalMyBatis.sessions(source),new DataSourceTransactionManager(source),"sqlite","","lineage_",new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000,16*1024*1024,30));
        var store=new LineageServiceImpl(repository,new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator()),
            new DruidValueLineageDecider(),TableNameMapper.empty(),NameDictionary.empty(),"on-demand",reads,new LineagePublicationLimitsDO(5000,536870912,500000,2000000,3600));
        if(engine.equals("workspace")) {
            Class<?> factory=Class.forName("com.icbc.val.infrastructure.lineage.workspace.LineagePublicationWorkspaces");
            Object instance=factory.getConstructor(String.class,String.class,long.class,int.class,int.class)
                .newInstance("workspace",run.resolve("work").toString(),8L*1024*1024*1024,64*1024*1024,256);
            var setter=LineageServiceImpl.class.getDeclaredMethod("publicationWorkspaceFactory",Class.forName("com.icbc.val.domain.model.lineage.LineagePublicationWorkspaceFactory"));
            setter.setAccessible(true);setter.invoke(store,instance);
        }
        List<ImportFile> files=new ArrayList<>();int changed=0,index=0;
        for(var row:manifest.path("documents")) {
            boolean change=workload.equals("full") || workload.equals("partial") && index<20;
            String path=change?"changedPath":"path",sha=change?"changedSha256":"sha256";
            var scope=row.path("application").isNull()?null:new ImportScope(row.path("application").asText(),row.path("schema").asText(),row.path("catalogVersion").asLong());
            files.add(new ImportFile(scope==null?BusinessLine.from(row.path("line").asText()):null,row.path("filename").asText(),null,
                fixture.resolve(row.path(path).asText()),scope,new ImportDecision("update",row.path("id").asText(),row.path("hash").asText(),row.path(sha).asText())));
            if(change)changed++;index++;
        }
        var queries=new LineageQueryServiceImpl(store,reads,false,false,false,false,"on-demand");
        if(queries.stats("raw").documents()!=expected)throw new AssertionError("Unexpected initial corpus");
        AtomicLong requests=new AtomicLong(),retries=new AtomicLong();List<String> errors=Collections.synchronizedList(new ArrayList<>());
        var readers=Executors.newFixedThreadPool(2,task->{Thread thread=new Thread(task,"paired-reader");thread.setDaemon(true);return thread;});List<Future<?>> futures=new ArrayList<>();
        for(int reader=0;reader<2;reader++)futures.add(readers.submit(()->{
            while(RUNNING.get()) {
                try {
                    for(String view:List.of("raw","mapped"))if(queries.stats(view).documents()!=expected)throw new AssertionError("Partial corpus became visible");
                    requests.incrementAndGet();
                }catch(com.icbc.val.domain.model.lineage.exception.LineageReadVersionException refresh){retries.incrementAndGet();}
                catch(Throwable failure){if(errors.size()<20)errors.add(failure.getClass().getName());}
                try{Thread.sleep(100);}catch(InterruptedException end){return;}
            }
        }));
        metric("import-start");long started=System.nanoTime();var last=new long[]{0};
        try {
            var result=store.importFiles(files,false,progress->{
                long now=System.currentTimeMillis();if(now-last[0]>1000){try{metric(progress.phase());}catch(Exception e){throw new IllegalStateException(e);}last[0]=now;}
            });
            double seconds=(System.nanoTime()-started)/1e9;RUNNING.set(false);for(var future:futures)future.get(30,TimeUnit.SECONDS);
            if(result.changed()!=changed || result.updated()!=changed || result.added()!=0 || result.unchanged()!=expected-changed)throw new AssertionError("Unexpected import result");
            if(!errors.isEmpty())throw new AssertionError("Concurrent read failure: "+errors);
            if(store.snapshot().raw()!=null || store.snapshot().mapped()!=null || !store.snapshot().documents().isEmpty())throw new AssertionError("Full graph remained published");
            metric("complete");
            Map<String,Object> report=new LinkedHashMap<>();report.put("verified",true);report.put("engine",engine);report.put("workload",workload);
            report.put("documents",expected);report.put("changed",changed);report.put("seconds",seconds);report.put("sampledHeapPeak",HEAP.get());
            report.put("readerRequests",requests.get());report.put("readerVersionRetries",retries.get());report.put("readerErrors",errors);
            report.put("result",result);report.put("maxHeap",Runtime.getRuntime().maxMemory());
            report.put("availableProcessors",Runtime.getRuntime().availableProcessors());
            Files.writeString(run.resolve("java-result.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        }finally {
            RUNNING.set(false);readers.shutdownNow();sampler.shutdownNow();store.close();repository.close();
        }
    }
}
