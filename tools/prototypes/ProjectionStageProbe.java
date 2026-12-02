package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.*;
import com.icbc.val.domain.model.lineage.LineageWorkContext;
import com.icbc.val.infrastructure.lineage.workspace.LineageSqliteWorkCollections;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.*;

/** Replays real persisted projection rows through the production differ and an isolated prototype.
 * Deliberately excludes graph construction, query projection, upload and application publication.
 */
public final class ProjectionStageProbe {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final List<String> TABLES=StructuredProjectionStage.TABLES;
    private final Connection source;
    private final Set<String> selected=new HashSet<>();
    private final String workload;
    private long sourcePasses,sourceRows;

    private ProjectionStageProbe(Connection source,String workload)throws SQLException {
        this.source=source;this.workload=workload;
        try(var statement=source.createStatement();var rows=statement.executeQuery("SELECT id FROM lineage_documents ORDER BY id LIMIT 20")) {
            while(rows.next())selected.add(rows.getString(1));
        }
    }
    private Map<String,Object> transform(Map<String,Object> row) {
        if(workload.equals("full") || workload.equals("partial")&&selected.contains(row.get("document")))
            row.put("projection_stage_probe_revision",2);
        return row;
    }
    private Stream<Map<String,Object>> records(String name,boolean orderedById) {
        sourcePasses++;
        try {
            var statement=source.createStatement();
            String order=orderedById||!name.equals("entities")?"id":"CASE WHEN id LIKE 'column:%' THEN 1 ELSE 0 END,id";
            var rows=statement.executeQuery("SELECT detail FROM lineage_"+name+" ORDER BY "+order);
            var iterator=new Iterator<Map<String,Object>>() {
                boolean ready,done;
                public boolean hasNext(){try{if(!ready&&!done){ready=rows.next();done=!ready;}return ready;}catch(Exception e){throw new IllegalStateException(e);}}
                public Map<String,Object> next(){if(!hasNext())throw new NoSuchElementException();ready=false;
                    try{sourceRows++;return transform(JSON.readValue(rows.getString(1),LinkedHashMap.class));}catch(Exception e){throw new IllegalStateException(e);}}
            };
            return StreamSupport.stream(Spliterators.spliteratorUnknownSize(iterator,Spliterator.ORDERED),false).onClose(()->{
                try{rows.close();statement.close();}catch(SQLException e){throw new IllegalStateException(e);}
            });
        }catch(SQLException e){throw new IllegalStateException(e);}
    }
    private static Object invoke(Object object,String name,Class<?>[] types,Object... args)throws Exception {
        Method method=object.getClass().getDeclaredMethod(name,types);method.setAccessible(true);
        try{return method.invoke(object,args);}catch(InvocationTargetException e){
            if(e.getCause() instanceof Exception cause)throw cause;throw e;
        }
    }
    @SuppressWarnings("unchecked") private static Set<String> ids(Object diff,String name)throws Exception {
        return (Set<String>)invoke(diff,name,new Class<?>[0]);
    }
    private Map<String,Object> baseline(Connection target,Path work)throws Exception {
        Map<String,Object> result=new LinkedHashMap<>(); Map<String,Long> counts=new LinkedHashMap<>();
        var source = new org.springframework.jdbc.datasource.SingleConnectionDataSource(target, true);
        var factory = com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(source).getSqlSessionFactory();
        factory.getConfiguration().setEnvironment(new org.apache.ibatis.mapping.Environment("projection-probe",
                new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(), source));
        try(var workspace=new LineageSqliteWorkCollections(work,4L*1024*1024*1024,64*1024*1024,256);
            var context=new LineageWorkContext(workspace);
            var session=factory.openSession(source.getConnection())) {
            var writer=new IncrementalProjectionWriter(target,session.getMapper(com.icbc.val.infrastructure.mapper.LineageImportMapper.class),JSON,name->"lineage_"+name,false,ignored->{});
            Map<String,Object> diffs=new LinkedHashMap<>();Map<String,Double> seconds=new LinkedHashMap<>();
            for(String name:TABLES) {
                long start=System.nanoTime(); Supplier<Stream<Map<String,Object>>> input=()->records(name,false);
                Object diff=invoke(writer,"diff",new Class<?>[]{String.class,String.class,Supplier.class},name,StructuredProjectionStage.columns(name),input);
                diffs.put(name,diff);
                for(String kind:List.of("added","updated","removed"))counts.merge(kind,(long)ids(diff,kind).size(),Long::sum);
                seconds.put(name,(System.nanoTime()-start)/1e9);metric("prepared-"+name,seconds.get(name));
            }
            long start=System.nanoTime();
            for(String name:List.of("relations","derivations"))invoke(writer,"delete",new Class<?>[]{String.class,Iterable.class},name,ids(diffs.get(name),"removed"));
            for(String name:TABLES) {
                Object diff=diffs.get(name);Supplier<Stream<Map<String,Object>>> input=()->records(name,false);
                invoke(writer,"upsert",new Class<?>[]{diff.getClass(),Supplier.class},diff,input);
            }
            Set<String> removed=ids(diffs.get("entities"),"removed");
            invoke(writer,"delete",new Class<?>[]{String.class,Iterable.class},"entities",removed.stream().filter(id->id.startsWith("column:")).toList());
            invoke(writer,"delete",new Class<?>[]{String.class,Iterable.class},"entities",removed.stream().filter(id->!id.startsWith("column:")).toList());
            result.put("applySeconds",(System.nanoTime()-start)/1e9);result.put("prepareSeconds",seconds);
            result.put("workspace",workspace.statistics());result.put("changes",counts);
        }
        return result;
    }
    private Map<String,Object> staged(Connection target,Path run,boolean compact)throws Exception {
        Map<String,Object> result=new LinkedHashMap<>();Map<String,Double> seconds=new LinkedHashMap<>();
        try(var stage=stage(run.resolve("stage.sqlite3"),4L*1024*1024*1024,16*1024*1024,compact)) {
            for(String name:TABLES) {
                long start=System.nanoTime();stage.prepare(name,target,()->records(name,false));
                seconds.put(name,(System.nanoTime()-start)/1e9);metric("prepared-"+name,seconds.get(name));
            }
            long start=System.nanoTime();result.put("changes",stage.apply(target));
            result.put("applySeconds",(System.nanoTime()-start)/1e9);result.put("prepareSeconds",seconds);result.put("workspace",stage.statistics());
        }
        return result;
    }
    private Map<String,Object> verify(Connection target)throws Exception {
        Map<String,Object> verification=new LinkedHashMap<>();
        for(String name:TABLES) {
            long count=0;MessageDigest hash=MessageDigest.getInstance("SHA-256");
            try(var statement=target.createStatement();var actual=statement.executeQuery("SELECT "+StructuredProjectionStage.columns(name)+" FROM lineage_"+name+" ORDER BY id");
                var expected=records(name,true)) {
                var input=expected.iterator();
                while(input.hasNext()) {
                    if(!actual.next())throw new AssertionError("Missing target row: "+name);
                    var row=input.next();String detail=JSON.writeValueAsString(row);
                    Object[] values=StructuredProjectionStage.values(name,row,detail);
                    for(int column=0;column<values.length;column++) {
                        Object value=actual.getObject(column+1),wanted=values[column];
                        boolean matches=column==values.length-1?JSON.readTree(String.valueOf(value)).equals(JSON.readTree(String.valueOf(wanted))):
                                value instanceof Number a&&wanted instanceof Number b?a.longValue()==b.longValue():Objects.equals(value,wanted);
                        if(!matches)throw new AssertionError("Different row: "+name+" column="+column+" id="+row.get("id"));
                    }
                    // Verification compares every typed column and JSON tree; digest is supplemental.
                    byte[] bytes=JSON.writeValueAsBytes(values);hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());hash.update(bytes);count++;
                }
                if(actual.next())throw new AssertionError("Unexpected target rows: "+name);
            }
            verification.put(name,Map.of("rows",count,"expectedSha256",HexFormat.of().formatHex(hash.digest()),"everyColumnAndJsonTreeMatched",true));
        }
        try(var statement=target.createStatement();var rows=statement.executeQuery("PRAGMA foreign_key_check")) {
            if(rows.next())throw new AssertionError("Foreign-key failure");
        }
        try(var statement=target.createStatement();var rows=statement.executeQuery("PRAGMA integrity_check")) {
            if(!rows.next()||!rows.getString(1).equals("ok"))throw new AssertionError("Integrity failure");
        }
        return verification;
    }
    private static void metric(String stage,double seconds)throws Exception {
        System.out.println("METRIC "+JSON.writeValueAsString(Map.of("stage",stage,"seconds",seconds)));System.out.flush();
    }
    private static Connection readonly(Path file)throws SQLException {
        var config=new org.sqlite.SQLiteConfig();config.setReadOnly(true);return config.createConnection("jdbc:sqlite:"+file.toAbsolutePath());
    }
    public static void main(String[] args)throws Exception {
        if(args[0].equals("selftest")){
            Path dir=Path.of(args[1]);selftest(dir.resolve("staged"),false);selftest(dir.resolve("compact"),true);
            Files.writeString(dir.resolve("result.json"),JSON.writeValueAsString(Map.of("verified",true,"engines",List.of("staged","compact"))));return;
        }
        Path run=Path.of(args[0]),fixture=Path.of(args[1]);String engine=args[2],workload=args[3];
        if(!Set.of("baseline","staged","compact").contains(engine)||!Set.of("none","partial","full").contains(workload))throw new IllegalArgumentException();
        AtomicLong peak=new AtomicLong();var sampler=Executors.newSingleThreadScheduledExecutor();
        Map<String,Object> report=new LinkedHashMap<>();
        try(var source=readonly(fixture);var target=DriverManager.getConnection("jdbc:sqlite:"+run.resolve("target.sqlite3").toAbsolutePath())) {
            try(var statement=target.createStatement()){statement.execute("PRAGMA foreign_keys=ON");statement.execute("PRAGMA journal_mode=WAL");statement.execute("PRAGMA cache_size=-8192");}
            target.setAutoCommit(false);var probe=new ProjectionStageProbe(source,workload);
            sampler.scheduleAtFixedRate(()->peak.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max),0,20,TimeUnit.MILLISECONDS);
            long started=System.nanoTime();report.put("measurementStartUptimeMillis",ManagementFactory.getRuntimeMXBean().getUptime());
            try {
                report.putAll(engine.equals("baseline")?probe.baseline(target,run.resolve("work")):probe.staged(target,run,engine.equals("compact")));
                target.commit();
            }catch(Throwable failure){target.rollback();throw failure;}
            report.put("seconds",(System.nanoTime()-started)/1e9);report.put("measurementEndUptimeMillis",ManagementFactory.getRuntimeMXBean().getUptime());
            sampler.shutdownNow();report.put("sampledHeapPeak",peak.get());report.put("sourcePasses",probe.sourcePasses);report.put("sourceRows",probe.sourceRows);
            report.put("engine",engine);report.put("workload",workload);report.put("maxHeap",Runtime.getRuntime().maxMemory());
            Files.writeString(run.resolve("measurement.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
            report.put("verification",probe.verify(target));report.put("verified",true);
            Files.writeString(run.resolve("result.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
            metric("verified",((Number)report.get("seconds")).doubleValue());
        }finally{sampler.shutdownNow();}
    }

    private static void selftest(Path directory,boolean compact)throws Exception {
        Files.createDirectories(directory);List<String> passed=new ArrayList<>();
        try(var target=DriverManager.getConnection("jdbc:sqlite:"+directory.resolve("target.sqlite3"));var statement=target.createStatement()) {
            statement.execute("CREATE TABLE lineage_entities(id TEXT PRIMARY KEY,type TEXT,parent_id TEXT REFERENCES lineage_entities(id),detail TEXT)");
            statement.execute("CREATE TABLE lineage_derivations(id TEXT PRIMARY KEY,document_id TEXT,ordinal INTEGER,target TEXT,detail TEXT)");
            statement.execute("CREATE TABLE lineage_relations(id TEXT PRIMARY KEY,document_id TEXT,derivation_id TEXT,source TEXT,target TEXT,source_ordinal INTEGER,path TEXT,business_tag TEXT,detail TEXT)");
            target.setAutoCommit(false);
            for(String id:List.of("same","reorder","number","array","removed","changed","z:\uD83E\uDDEA","z:\uD83E\uDDEC")) {
                Map<String,Object> row=entity(id);row.put("value",id.equals("array")?List.of(1,2):1);
                try(var insert=target.prepareStatement("INSERT INTO lineage_entities VALUES (?,?,NULL,?)")){insert.setString(1,id);insert.setString(2,"table");insert.setString(3,JSON.writeValueAsString(row));insert.executeUpdate();}
            }
            target.commit();List<Map<String,Object>> candidates=new ArrayList<>();
            for(String id:List.of("same","reorder","number","array","added","changed","z:\uE000","z:\uD83E\uDDEC")) {
                Map<String,Object> row=entity(id);row.put("value",id.equals("array")?List.of(2,1):id.equals("changed")?2:1);
                if(id.equals("number"))row.put("value",1.0);
                if(id.equals("reorder")){var reverse=new LinkedHashMap<String,Object>();var keys=new ArrayList<>(row.keySet());Collections.reverse(keys);for(String key:keys)reverse.put(key,row.get(key));row=reverse;}
                candidates.add(row);
            }
            try(var stage=stage(directory.resolve("stage.sqlite3"),16*1024*1024,1024*1024,compact)) {
                stage.prepare("entities",target,candidates::stream);
                stage.prepare("derivations",target,Stream::empty);stage.prepare("relations",target,Stream::empty);
                var counts=stage.apply(target);
                if(!counts.equals(Map.of("added",2L,"updated",3L,"removed",2L)))throw new AssertionError(counts);
                for(var wanted:candidates)try(var select=target.prepareStatement("SELECT detail FROM lineage_entities WHERE id=?")) {
                    select.setString(1,String.valueOf(wanted.get("id")));try(var rows=select.executeQuery()){
                        if(!rows.next()||!JSON.readTree(rows.getString(1)).equals(JSON.valueToTree(wanted)))throw new AssertionError("Bad stage result");
                    }
                }
                passed.add("add-update-delete-key-order-array-order-numeric-types");
                target.rollback();
                try(var rows=statement.executeQuery("SELECT count(*) FROM lineage_entities WHERE id='removed'")){rows.next();if(rows.getInt(1)!=1)throw new AssertionError("Rollback lost old row");}
                passed.add("target-transaction-rollback");passed.add("unicode-code-point-merge-order");
            }
            statement.execute("CREATE TRIGGER reject_fault BEFORE INSERT ON lineage_entities WHEN NEW.id='fault' BEGIN SELECT RAISE(ABORT,'prototype injected failure'); END");
            boolean failed=false;
            try(var stage=stage(directory.resolve("failure.sqlite3"),16*1024*1024,1024*1024,compact)) {
                stage.prepare("entities",target,()->Stream.concat(candidates.stream(),Stream.of(entity("fault"))));
                stage.prepare("derivations",target,Stream::empty);stage.prepare("relations",target,Stream::empty);
                stage.apply(target);
            }catch(SQLException expected){failed=true;target.rollback();}
            if(!failed)throw new AssertionError("Injected write failure was not observed");
            try(var rows=statement.executeQuery("SELECT detail FROM lineage_entities WHERE id='changed'")) {
                if(!rows.next()||JSON.readTree(rows.getString(1)).path("value").asInt()!=1)throw new AssertionError("Failed write changed original data");
            }
            passed.add("failed-write-rolls-back-original-values");
            boolean rejected=false;
            try(var stage=stage(directory.resolve("duplicate.sqlite3"),16*1024*1024,1024*1024,compact)) {
                stage.prepare("entities",target,()->Stream.of(entity("duplicate"),entity("duplicate")));
            }catch(SQLException expected){rejected=true;}
            if(!rejected)throw new AssertionError("Duplicate ID accepted");passed.add("duplicate-id-rejected-before-publication");
            rejected=false;
            try(var stage=stage(directory.resolve("oversize.sqlite3"),16*1024*1024,64,compact)) {
                stage.prepare("entities",target,()->Stream.of(entity("long".repeat(1000))));
            }catch(com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException expected){rejected=true;}
            if(!rejected)throw new AssertionError("Oversized row accepted");passed.add("single-record-limit");
            rejected=false;
            try(var ignored=stage(directory.resolve("disk-limit.sqlite3"),1,1024,compact)){}
            catch(IllegalStateException expected){rejected=true;}
            if(!rejected)throw new AssertionError("Disk limit ignored");passed.add("workspace-disk-limit");
            try(var rows=statement.executeQuery("SELECT count(*) FROM lineage_entities")){rows.next();if(rows.getInt(1)!=8)throw new AssertionError("Source was changed");}
        }
        Files.writeString(directory.resolve("result.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("verified",true,"checks",passed)));
        System.out.println("Self-test passed: "+passed.size());
    }
    private interface Stage extends AutoCloseable {
        void prepare(String name,Connection target,Supplier<Stream<Map<String,Object>>> source)throws Exception;
        Map<String,Long> apply(Connection target)throws Exception;
        Map<String,Long> statistics()throws Exception;
    }
    @SuppressWarnings("unchecked") private static Stage stage(Path file,long bytes,int characters,boolean compact)throws Exception {
        Object delegate=compact?new CompactProjectionStage(file,JSON,bytes,characters):new StructuredProjectionStage(file,JSON,bytes,characters);
        return new Stage() {
            public void prepare(String name,Connection target,Supplier<Stream<Map<String,Object>>> source)throws Exception {
                invoke(delegate,"prepare",new Class<?>[]{String.class,Connection.class,Supplier.class},name,target,source);
            }
            public Map<String,Long> apply(Connection target)throws Exception {
                return (Map<String,Long>)invoke(delegate,"apply",new Class<?>[]{Connection.class},target);
            }
            public Map<String,Long> statistics()throws Exception{return (Map<String,Long>)invoke(delegate,"statistics",new Class<?>[0]);}
            public void close()throws Exception{((AutoCloseable)delegate).close();}
        };
    }
    private static Map<String,Object> entity(String id) {
        Map<String,Object> row=new LinkedHashMap<>();row.put("id",id);row.put("type","table");row.put("parent_id",null);return row;
    }
}
