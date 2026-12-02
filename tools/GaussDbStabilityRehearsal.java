import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageDocumentIds;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.start.local.LineageLocalDataSourceConfig;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.alibaba.druid.pool.DruidDataSource;
import java.lang.management.ManagementFactory;
import java.lang.ref.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Finite full-data mutation/recovery sequence in the explicitly owned Java test schema. */
public final class GaussDbStabilityRehearsal {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static volatile String phase="startup";
    private static final ConcurrentMap<String,Long> PEAKS=new ConcurrentHashMap<>();
    private static final List<Map<String,Object>> STAGES=new ArrayList<>();
    private static Path workspace;
    private static void mark(String value){phase=value;System.out.println("PHASE="+value);}
    private static long settled() throws Exception {
        // Reclamation checkpoints only, outside operation timing and query latency reporting.
        for(int i=0;i<3;i++){System.gc();Thread.sleep(200);}
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
    @SuppressWarnings("unchecked")
    private static Map<String,String> fingerprints(LineageServiceImpl store) throws Exception {
        var method=MemoryWriteRehearsal.class.getDeclaredMethod("fingerprints",LineageServiceImpl.class);
        method.setAccessible(true);return (Map<String,String>)method.invoke(null,store);
    }
    private static void checkpoint(String name,WeakReference<LineageSnapshot> previous) throws Exception {
        mark("settled:"+name);long heap=settled();boolean collected=previous==null||previous.get()==null;
        STAGES.add(Map.of("name",name,"settled_heap_bytes",heap,"previous_snapshot_collected",collected));
        System.out.println("CHECKPOINT="+JSON.writeValueAsString(STAGES.get(STAGES.size()-1)));
        JSON.writerWithDefaultPrettyPrinter().writeValue(workspace.resolve("checkpoints.json").toFile(),STAGES);
        if(!collected)throw new AssertionError("Previous snapshot retained: "+name);
    }
    private static void publish(LineageServiceImpl store,Map<String,Object> entry) {
        Map<String,Object> patch=Map.of("format_version",1,"names",List.of(entry));
        store.publishCatalog(patch,store.previewCatalog(patch).previewToken());
    }
    private static Map<String,Object> nameEntry(LineageServiceImpl store) {
        var iterator=store.snapshot().mapped().projectedGraph().streamEntityRecordsForStorage().iterator();
        while(iterator.hasNext()) {
            var row=iterator.next();if(!"column".equals(row.get("type")))continue;
            var node=store.snapshot().mapped().node(String.valueOf(row.get("id")));
            if(String.valueOf(node.get("chinese_name")).isEmpty())continue;
            if(node.get("name_dictionary_basis") instanceof List<?> basis&&basis.size()==1&&basis.get(0) instanceof Map<?,?> chosen) {
                return store.snapshot().catalog().dictionary().entries().stream().filter(entry->
                        Objects.equals(entry.get("source_type"),chosen.get("source_type"))&&
                        Objects.equals(entry.get("table_name_en"),chosen.get("table_name_en"))&&
                        Objects.equals(entry.get("field_name_en"),chosen.get("field_name_en"))).findFirst().orElseThrow();
            }
        }
        throw new IllegalStateException("No displayed dictionary field");
    }
    public static void main(String[] args) throws Exception {
        var config=JSON.readTree(System.in);Path run=Path.of(args[0]);var selected=JSON.readTree(run.resolve("selected-document.json").toFile());
        workspace=run;boolean dictionaryOnly=args.length>1&&args[1].equals("--dictionary-only");
        if(!config.path("schema").asText().equals("lineage_java_test"))throw new IllegalArgumentException("Unexpected schema");
        String identifier=selected.path("id").asText(),line=selected.path("line").asText(),filename=selected.path("filename").asText();
        String original=Files.readString(run.resolve("selected-original.json"));
        ImportFile originalFile=new ImportFile(BusinessLine.from(line),filename,original);
        ObjectNode modified=(ObjectNode)JSON.readTree(original);modified.put("script_name",modified.path("script_name").asText()+".phase8-check");
        ImportFile changed=new ImportFile(BusinessLine.from(line),filename,JSON.writeValueAsString(modified));
        AtomicBoolean querying=new AtomicBoolean(true),sampling=new AtomicBoolean(true);
        AtomicInteger queries=new AtomicInteger();AtomicReference<Throwable> queryError=new AtomicReference<>();
        ExecutorService readers=Executors.newFixedThreadPool(2);
        Thread meter=new Thread(()->{while(sampling.get()){PEAKS.merge(phase,ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max);try{Thread.sleep(100);}catch(InterruptedException ignored){return;}}});
        meter.setDaemon(true);meter.start();
        try(DruidDataSource source=(DruidDataSource)new LineageLocalDataSourceConfig().lineageDataSource("gaussdb",
                config.path("jdbc_url").asText(),config.path("username").asText(),config.path("password").asText());
            LineageServiceImpl store=new LineageServiceImpl(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source,"gaussdb","lineage_java_test",JSON,false,"lineage_",false),
                new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator()),
                new DruidValueLineageDecider(),TableNameMapper.empty(),NameDictionary.empty())) {
            if(args.length>1&&args[1].equals("--restore")) {
                var current=store.snapshot().documents().get(identifier);
                if(current==null||!current.original().equals(JSON.readTree(original)))store.importFiles(List.of(originalFile),false);
                var patch=JSON.convertValue(JSON.readTree(run.resolve("initial-name-patch.json").toFile()),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
                store.publishCatalog(patch,store.previewCatalog(patch).previewToken());
                JSON.writeValue(run.resolve("restore-result.json").toFile(),Map.of("restored",true,"documents",store.snapshot().documents().size()));
                return;
            }
            if(store.snapshot().documents().size()!=1556||!store.snapshot().documents().get(identifier).original().equals(JSON.readTree(original)))throw new AssertionError("Selected baseline differs");
            JSON.writeValue(run.resolve("initial-name-patch.json").toFile(),Map.of("format_version",1,"names",store.snapshot().catalog().dictionary().entries()));
            mark("initial-fingerprints");Map<String,String> baseline=fingerprints(store);
            checkpoint("initial",null);
            for(int i=0;i<2;i++)readers.submit(()->{
                int index=0;
                try{while(querying.get()){
                    store.pinSnapshot();try{var snapshot=store.snapshot();
                        String query=switch(index++%3){case 0->"";case 1->"ID";default->"账户";};
                        var before=snapshot.revision();var result=snapshot.mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(query,"column","","all",""),0,50,"",null);
                        if(!store.snapshot().revision().equals(before)||((List<?>)result.get("items")).size()>50)throw new AssertionError("Mixed request snapshot");
                        queries.incrementAndGet();
                    }finally{store.unpinSnapshot();}
                    Thread.sleep(150);
                }}catch(Throwable error){queryError.set(error);}
            });
            Map<String,Object> originalName=null;boolean nameChanged=false;
            try {
                WeakReference<LineageSnapshot> previous;
                if(!dictionaryOnly) {
                CountDownLatch ready=new CountDownLatch(1),release=new CountDownLatch(1);
                AtomicReference<WeakReference<LineageSnapshot>> held=new AtomicReference<>();
                Thread holder=new Thread(()->{LineageSnapshot pinned=store.pinSnapshot();held.set(new WeakReference<>(pinned));ready.countDown();
                    try{release.await();if(store.snapshot()!=pinned)throw new AssertionError("Pinned request moved");}
                    catch(Throwable error){queryError.set(error);}finally{store.unpinSnapshot();Reference.reachabilityFence(pinned);}});
                holder.start();ready.await();
                try {
                    mark("update-with-pinned-request");store.importFiles(List.of(changed),false);
                    mark("retained-old-and-new");long both=settled();
                    if(held.get().get()==null||store.snapshot()==held.get().get())throw new AssertionError("Missing independent old/new snapshots");
                    STAGES.add(Map.of("name","old-and-new-retained","settled_heap_bytes",both,"old_snapshot_deliberately_retained",true));
                }finally{release.countDown();holder.join(10000);if(holder.isAlive())throw new AssertionError("Pinned request did not exit");}
                checkpoint("update-released",held.get());
                previous=new WeakReference<>(store.snapshot());
                mark("restore-original");store.importFiles(List.of(originalFile),false);checkpoint("restore-original",previous);
                if(!fingerprints(store).equals(baseline))throw new AssertionError("Restored graph differs");
                previous=new WeakReference<>(store.snapshot());mark("delete-one");store.deleteDocuments(new LineageDocumentIds(List.of(identifier)));
                if(store.snapshot().documents().size()!=1555)throw new AssertionError("Delete count");checkpoint("delete-one",previous);
                previous=new WeakReference<>(store.snapshot());mark("add-original");store.importFiles(List.of(originalFile),false);checkpoint("add-original",previous);
                if(!fingerprints(store).equals(baseline))throw new AssertionError("Reimported graph differs");
                }
                originalName=nameEntry(store);
                for(int cycle=0;cycle<(dictionaryOnly?8:2);cycle++) {
                    Map<String,Object> replacement=new LinkedHashMap<>(originalName);String needle="内存验证"+cycle;replacement.put("field_name_cn",needle);
                    previous=new WeakReference<>(store.snapshot());mark("rename-"+cycle);nameChanged=true;publish(store,replacement);
                    if(((Number)store.snapshot().mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(needle,"column","","all",""),0,50,"",null).get("total")).intValue()<1)throw new AssertionError("New dictionary name not searchable");
                    checkpoint("rename-"+cycle,previous);
                    previous=new WeakReference<>(store.snapshot());mark("restore-name-"+cycle);publish(store,originalName);nameChanged=false;
                    if(((Number)store.snapshot().mapped().search(new com.icbc.val.domain.model.lineage.query.LineageNodeFilterDO(needle,"column","","all",""),0,50,"",null).get("total")).intValue()!=0)throw new AssertionError("Stale dictionary search name");
                    checkpoint("restore-name-"+cycle,previous);
                }
                if(!fingerprints(store).equals(baseline))throw new AssertionError("Final graph differs");
            } finally {
                querying.set(false);readers.shutdown();readers.awaitTermination(30,TimeUnit.SECONDS);
                if(nameChanged&&originalName!=null)publish(store,originalName);
                var retained=store.snapshot().documents().get(identifier);
                if(retained==null||!retained.original().equals(JSON.readTree(original))){mark("recovery-restore-original");store.importFiles(List.of(originalFile),false);}
            }
            if(queryError.get()!=null)throw new AssertionError("Concurrent query failed",queryError.get());
            checkpoint("quiet-final",null);
            Map<String,Object> result=new LinkedHashMap<>();result.put("verified",true);result.put("documents",1556);
            result.put("queries",queries.get());result.put("query_errors",0);result.put("stages",STAGES);
            result.put("heap_peaks",new TreeMap<>(PEAKS));result.put("graph_fingerprints",baseline);
            result.put("original_document_and_dictionary_restored",true);result.put("database_primary_standby_switch_performed",false);
            result.put("document_transactions",dictionaryOnly?0:4);result.put("dictionary_transactions",dictionaryOnly?16:4);
            result.put("scope",dictionaryOnly?"one 3 GiB full component JVM, two readers, eight dictionary rename/restore cycles and a quiet final checkpoint; no document changes; explicit GC only at reclamation checkpoints":"one 3 GiB full component JVM, two readers, four real document transactions, four dictionary transactions, one long pinned request; explicit GC only at reclamation checkpoints, not a steady-state latency or long-duration leak certification");
            JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("java-result.json").toFile(),result);mark("complete");
        } finally {querying.set(false);readers.shutdownNow();readers.awaitTermination(10,TimeUnit.SECONDS);sampling.set(false);meter.interrupt();}
    }
}
