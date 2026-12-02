import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.sqlite.SQLiteDataSource;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/** Uses two newly owned schemas only; compares incremental writes with the full-write oracle. */
public final class IncrementalStorageRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final ObjectMapper CANONICAL = JSON.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final DruidValueLineageDecider PARSER = new DruidValueLineageDecider();
    private static final List<Map<String,Object>> RESULTS = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path sourcePath = Path.of(args[0]).toAbsolutePath(), output = Path.of(args[3]);
        String incremental = args[1], full = args[2];
        if (!incremental.matches("lineage_p21_[a-f0-9]{10}_inc") || !full.equals(incremental.replace("_inc", "_full")))
            throw new IllegalArgumentException("Expected newly owned rehearsal schemas");
        SQLiteDataSource sqlite = new SQLiteDataSource();
        sqlite.setUrl("jdbc:sqlite:" + sourcePath.toUri() + "?mode=ro");
        List<LineageStoredDocumentDO> corpus;
        try (var source = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(sqlite, "sqlite", "", JSON, false)) { corpus = source.loadDocuments(); }
        if (corpus.size() != 1556) throw new AssertionError("Unexpected fixture size");
        var database = new DriverManagerDataSource(System.getenv("LINEAGE_DB_URL"), System.getenv("LINEAGE_DB_USERNAME"), System.getenv("LINEAGE_DB_PASSWORD"));
        try (var inc = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(database, "gaussdb", incremental, JSON, true, "lineage_", false);
             var reference = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(database, "gaussdb", full, JSON, true, "lineage_", false)) {
            seed(inc, reference, corpus.subList(0,1102));
            compare(database, incremental, full);
            // Later steps build one raw candidate at a time; storage timing excludes graph construction.
            runAddition(database, inc, reference, incremental, full, corpus, 1102, 1252);
            runAddition(database, inc, reference, incremental, full, corpus, 1252, 1556);
            var first = corpus.get(0);
            var changedJson = first.original().deepCopy();
            if (changedJson.isObject()) ((com.fasterxml.jackson.databind.node.ObjectNode)changedJson).put("_incremental_verification", true);
            var changed = new LineageStoredDocumentDO(first.id(), first.line(), first.filename(), first.hash()+"-verification",
                    changedJson, first.normalized(), first.issues(), Instant.now());
            var updated = new ArrayList<>(corpus); updated.set(0,changed);
            LineageGraph updatedGraph = graph(updated);
            timed("update_one_incremental", () -> publish(inc, List.of(changed), List.of(), updatedGraph, ignored -> {}));
            timed("update_one_reference", () -> reference.replaceAll(updated, updatedGraph));
            compare(database, incremental, full);
            var beforeFailure = fingerprints(database, incremental);
            DatabaseRevision revision = inc.revision();
            try {
                publish(inc, List.of(first), List.of(), updatedGraph, p -> {
                    if (p.phase().equals("committing")) throw new AssertionError("injected pre-commit failure");
                });
                throw new IllegalStateException("Rollback injection not reached");
            } catch (AssertionError expected) {
                if (!expected.getMessage().equals("injected pre-commit failure")) throw expected;
            }
            if (!revision.equals(inc.revision()) || !beforeFailure.equals(fingerprints(database, incremental)))
                throw new AssertionError("Rollback changed committed state");
            var remaining = new ArrayList<>(updated.subList(1,updated.size()));
            LineageGraph deletion = graph(remaining);
            timed("delete_one_incremental", () -> publish(inc, List.of(), List.of(first.id()), deletion, ignored -> {}));
            timed("delete_one_reference", () -> reference.replaceAll(remaining, deletion));
            compare(database, incremental, full);
            if (inc.loadDocuments().size()!=1555) throw new AssertionError("Reload mismatch");
        }
        Map<String,Object> result = Map.of("status","passed","fixture_documents",1556,"incremental_schema",incremental,
                "reference_schema",full,"rows_equivalent",true,"rollback_verified",true,"timings",RESULTS);
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        System.out.println(JSON.writeValueAsString(result));
    }

    private static void seed(LineageRepositoryImpl inc, LineageRepositoryImpl reference, List<LineageStoredDocumentDO> base) {
        LineageGraph initial = graph(base);
        timed("seed_incremental", () -> publish(inc, base, List.of(), initial, ignored -> {}));
        timed("seed_reference", () -> reference.replaceAll(base, initial));
    }

    private static void runAddition(DataSource database, LineageRepositoryImpl inc, LineageRepositoryImpl reference,
                                    String incremental, String full, List<LineageStoredDocumentDO> corpus, int start, int end) throws Exception {
        List<LineageStoredDocumentDO> next = corpus.subList(0,end), added = corpus.subList(start,end);
        LineageGraph candidate = graph(next);
        Map<String,String> unchanged = physicalRows(database, incremental);
        List<ImportProgress> counts = new ArrayList<>();
        timed("add_"+added.size()+"_incremental", () -> publish(inc, added, List.of(), candidate, counts::add));
        Map<String,String> after = physicalRows(database, incremental);
        for (var entry : unchanged.entrySet()) if (!entry.getValue().equals(after.get(entry.getKey())))
            throw new AssertionError("Unchanged document was physically rewritten: "+entry.getKey());
        long previous = 0, total = 0;
        for (var p : counts) if (p.phase().equals("writing") && p.total()>0) {
            if (p.completed()<previous || total>0 && p.total()!=total) throw new AssertionError("Invalid progress");
            previous=p.completed();total=p.total();
        }
        if (previous!=total || total==0) throw new AssertionError("Incomplete counted progress");
        RESULTS.get(RESULTS.size()-1).put("executed_rows",total);
        RESULTS.get(RESULTS.size()-1).put("unchanged_documents_not_rewritten",unchanged.size());
        timed("add_"+added.size()+"_reference", () -> reference.replaceAll(next, candidate));
        compare(database,incremental,full);
    }

    private static LineageGraph graph(List<LineageStoredDocumentDO> documents) {
        return new LineageGraph(documents.stream().map(LineageStoredDocumentDO::normalized).toList(),
                documents.stream().flatMap(d->d.issues().stream()).toList(), PARSER);
    }

    private static void publish(LineageRepositoryImpl repository, List<LineageStoredDocumentDO> changed,
                                List<String> removed, LineageGraph graph, Consumer<ImportProgress> progress) {
        String id=UUID.randomUUID().toString(); var lease=repository.acquireWrite(id,600000);
        long[] last={0};
        try {
            repository.applyChanges(changed,removed,graph, p->{
                        progress.accept(p);
                        if(System.currentTimeMillis()-last[0]>10000){last[0]=System.currentTimeMillis();
                            System.out.println("PROGRESS "+p.phase()+" "+p.completed()+"/"+p.total());}
                    },lease,repository.revision());
        } finally { repository.releaseWrite(lease); }
    }

    private static ImportBatch batch(){return new ImportBatch(UUID.randomUUID().toString(),1,0,1,0,Instant.now());}

    private static void timed(String label,Runnable action){
        System.out.println("START "+label); long start=System.nanoTime();action.run();
        Map<String,Object> result=new LinkedHashMap<>();result.put("step",label);result.put("elapsed_ms",(System.nanoTime()-start)/1_000_000L);
        RESULTS.add(result);System.out.println("DONE "+result);
    }

    private static Map<String,String> physicalRows(DataSource database,String schema)throws Exception{
        Map<String,String> result=new HashMap<>();
        try(var c=database.getConnection();var s=c.createStatement();var r=s.executeQuery("SELECT id,ctid::text,xmin::text FROM "+schema+".lineage_documents")){
            while(r.next())result.put(r.getString(1),r.getString(2)+":"+r.getString(3));
        }return result;
    }

    private static void compare(DataSource database,String incremental,String full)throws Exception{
        var a=fingerprints(database,incremental);var b=fingerprints(database,full);
        if(!a.equals(b))throw new AssertionError("Projection differs: "+a+" versus "+b);
        System.out.println("EQUIVALENT "+incremental+" "+full);
    }

    private static Map<String,String> fingerprints(DataSource database,String schema)throws Exception{
        Map<String,String> result=new LinkedHashMap<>();
        try(var c=database.getConnection()){
            c.setAutoCommit(false);c.setReadOnly(true);
            for(String name:List.of("documents","entities","derivations","relations","issues","payloads")){
                String columns=name.equals("issues")?"code,severity,document_id,location,message,data"
                        :name.equals("payloads")?"key,md5(encode(data,'hex'))":"*";
                List<String> hashes=new ArrayList<>();
                try(var s=c.createStatement()){s.setFetchSize(500);
                    try(var r=s.executeQuery("SELECT "+columns+" FROM "+schema+".lineage_"+name)){
                        while(r.next()){
                            List<Object> values=new ArrayList<>();
                            for(int i=1;i<=r.getMetaData().getColumnCount();i++){
                                String value=r.getString(i),label=r.getMetaData().getColumnName(i);
                                values.add(value!=null && List.of("detail","issues","data").contains(label)?JSON.readValue(value,Object.class):value);
                            }
                            hashes.add(com.icbc.val.domain.model.lineage.util.LineageDigestUtils.sha256(CANONICAL.writeValueAsBytes(values)));
                        }
                    }
                }
                Collections.sort(hashes);MessageDigest digest=MessageDigest.getInstance("SHA-256");
                for(String hash:hashes)digest.update(hash.getBytes(StandardCharsets.UTF_8));
                result.put(name,hashes.size()+":"+HexFormat.of().formatHex(digest.digest()));
            }c.rollback();
        }return result;
    }
}
