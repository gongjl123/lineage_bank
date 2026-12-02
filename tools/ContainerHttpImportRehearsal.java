import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Real upload/preview/job/query HTTP traffic from a separate limited client container. */
public final class ContainerHttpImportRehearsal {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final String BASE = "http://127.0.0.1:8770";
    private static final AtomicBoolean RUNNING = new AtomicBoolean(true);
    private static final AtomicLong REQUESTS = new AtomicLong(), RETRIES = new AtomicLong(), MAX_LATENCY = new AtomicLong();
    private static final AtomicLong MAX_REFRESH_WINDOW = new AtomicLong();
    private static final Set<String> REVISIONS = ConcurrentHashMap.newKeySet();
    private static final List<String> ERRORS = Collections.synchronizedList(new ArrayList<>());
    private static Path out;
    private static volatile String lastRequest="";
    private static final List<Map<String,Object>> batches = new ArrayList<>();
    private static final class Refreshing extends RuntimeException { }

    private static JsonNode field(JsonNode node, String name) {
        if (node.has(name)) return node.path(name);
        return node.path(name.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT));
    }
    private static void save(String name, Object value) throws Exception {
        var temp = out.resolve(name + ".tmp");
        Files.writeString(temp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
        Files.move(temp, out.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    private static void progress(String phase, String line, int done, int total) throws Exception {
        var value = Map.of("phase", phase, "line", line, "done", done, "total", total, "timeMillis", System.currentTimeMillis());
        save("http-progress.json", value); System.out.println(JSON.writeValueAsString(value)); System.out.flush();
    }
    private static JsonNode request(String route, String method, Object body, Path file, boolean read) throws Exception {
        if(!read)lastRequest=method+" "+route;
        var builder = HttpRequest.newBuilder(URI.create(BASE + "/lineage-service/" + route)).timeout(Duration.ofSeconds(90));
        var publisher = file != null ? HttpRequest.BodyPublishers.ofFile(file)
            : body != null ? HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)) : HttpRequest.BodyPublishers.noBody();
        builder.header("Content-Type", file == null ? "application/json" : "application/octet-stream").method(method, publisher);
        long start = System.nanoTime();
        var response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        var json = JSON.readTree(response.body());
        if (response.statusCode() == 409 && response.body().contains("SNAPSHOT_REFRESHING")) throw new Refreshing();
        if (response.statusCode() >= 400 || !json.path("code").asText().equals("0"))
            throw new IllegalStateException(route + " HTTP " + response.statusCode() + ": " + response.body().substring(0, Math.min(1500,response.body().length())));
        if (read) {
            REQUESTS.incrementAndGet();MAX_LATENCY.accumulateAndGet((System.nanoTime()-start)/1_000_000, Math::max);
            String epoch = response.headers().firstValue("X-Lineage-Epoch").orElseThrow();
            String revision = response.headers().firstValue("X-Lineage-Revision").orElseThrow();
            String publication = response.headers().firstValue("X-Lineage-Publication").orElseThrow();
            REVISIONS.add(epoch + ":" + revision + ":" + publication);
        }
        return json.path("result");
    }
    private static JsonNode get(String route, boolean read) throws Exception {
        return request(route,"GET",null,null,read);
    }
    private static JsonNode waitJob(String id, String line, boolean preview) throws Exception {
        long deadline = System.nanoTime()+Duration.ofMinutes(40).toNanos();
        String previousStage="";
        while (System.nanoTime()<deadline) {
            var job = get("import-jobs/" + id, false);
            String status = job.path("status").asText();
            String stage=status+":"+job.path("phase").asText()+":"+job.path("message").asText();
            if(!stage.equals(previousStage)) {
                Files.writeString(out.resolve("http-stages.jsonl"),JSON.writeValueAsString(Map.of("jobId",id,"line",line,
                    "preview",preview,"status",status,"phase",job.path("phase").asText(),"message",job.path("message").asText(),
                    "timeMillis",System.currentTimeMillis()))+"\n",java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
                previousStage=stage;
            }
            if (status.equals("succeeded") || status.equals("failed")) {
                save(line + (preview ? "-preview-job.json" : "-import-job.json"),job);
                if (!status.equals("succeeded")) throw new AssertionError("Import job failed: " + job);
                if (field(job,"dryRun").asBoolean()!=preview) throw new AssertionError("Unexpected preview mode");
                return job.path("result");
            }
            progress((preview ? "preview-" : "import-")+job.path("phase").asText(),line,
                job.path("processed").asInt(),job.path("total").asInt());
            Thread.sleep(1000);
        }
        throw new IllegalStateException("HTTP job timeout");
    }
    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]); out = Path.of(args[1]);
        var manifest = JSON.readTree(Files.readString(fixture.resolve("fixture.json")));
        int expected = manifest.path("documents").size();
        boolean ready=false;
        boolean restoreStd=args.length>3 && args[3].equals("restore-std");
        boolean onlyStd=restoreStd || args.length>3 && args[3].equals("only-std");
        String inputPath=restoreStd ? "path" : "changedPath";
        for(int attempt=0;attempt<120;attempt++) {
            try {
                var response=HTTP.send(HttpRequest.newBuilder(URI.create(BASE+"/")).timeout(Duration.ofSeconds(5)).build(),HttpResponse.BodyHandlers.discarding());
                if(response.statusCode()==200){ready=true;break;}
            } catch(java.io.IOException unavailable) { }
            Thread.sleep(1000);
        }
        if (!ready) throw new AssertionError("Application page unavailable");
        if (get("stats?view=raw",true).path("documents").asInt()!=expected) throw new AssertionError("Initial corpus differs");
        String node = args[2];
        String graph = "graph?" + "id="+URLEncoder.encode(node,StandardCharsets.UTF_8)+"&view=raw&direction=upstream&depth=1&maxNodes=50&maxEdges=100";
        var initialGraph = get(graph,true);
        if (!initialGraph.path("nodes").isArray()) throw new AssertionError("Invalid graph response");
        if(args.length>3 && args[3].equals("smoke")) {
            save("http-smoke.json",Map.of("verified",true,"documents",expected,"node",node,"readVersions",REVISIONS));return;
        }
        var readers = Executors.newFixedThreadPool(2);
        List<Future<?>> futures = new ArrayList<>();
        for (int reader=0;reader<2;reader++) {
            final int kind=reader;
            futures.add(readers.submit(()-> {
                long refreshingSince=0;
                while (RUNNING.get()) {
                    try {
                        if (kind==0) {
                            if (get("stats?view=mapped",true).path("documents").asInt()!=expected) throw new AssertionError("Partial corpus visible");
                        } else {
                            var value=get(graph,true);
                            if (!value.path("nodes").isArray() || value.path("nodes").size()>50 || value.path("edges").size()>100)
                                throw new AssertionError("Invalid bounded graph");
                        }
                        if(refreshingSince!=0) {
                            MAX_REFRESH_WINDOW.accumulateAndGet((System.nanoTime()-refreshingSince)/1_000_000,Math::max);
                            refreshingSince=0;
                        }
                    } catch (Refreshing refresh) {
                        RETRIES.incrementAndGet();
                        if(refreshingSince==0)refreshingSince=System.nanoTime();
                        MAX_REFRESH_WINDOW.accumulateAndGet((System.nanoTime()-refreshingSince)/1_000_000,Math::max);
                    }
                    catch (Throwable failure) { if (ERRORS.size()<20) ERRORS.add(failure.toString()); }
                    try {Thread.sleep(500);} catch (InterruptedException stopped) {return;}
                }
            }));
        }
        long overall=System.nanoTime();
        try {
            // The page accepts one business line per upload session. Preserve
            // that rule and record all four batches independently.
            for (String line : onlyStd ? List.of("std") : List.of("ybt","east","standard","std")) {
                List<JsonNode> rows = new ArrayList<>();
                for (var row:manifest.path("documents")) if(row.path("line").asText().equals(line)) rows.add(row);
                if(rows.isEmpty())continue;
                long started=System.nanoTime();
                List<Map<String,Object>> documents = new ArrayList<>(), decisions = new ArrayList<>();
                for(var row:rows) {
                    Path path=fixture.resolve(row.path(inputPath).asText());
                    documents.add(Map.of("filename",row.path("filename").asText(),"size",Files.size(path),"last_modified",0));
                    decisions.add(Map.of("filename",row.path("filename").asText(),"action","update","target_id",row.path("id").asText(),
                        "expected_hash",row.path(restoreStd ? "changedSha256" : "hash").asText(),
                        "incoming_hash",row.path(restoreStd ? "hash" : "changedSha256").asText()));
                }
                progress("upload",line,0,rows.size());
                var session=request("import-sessions?line="+line,"POST",Map.of("documents",documents),null,false);
                String route="import-sessions/"+session.path("id").asText();
                int index=0;
                for(var row:rows) {
                    request(route+"/files/"+index,"PUT",null,fixture.resolve(row.path(inputPath).asText()),false);
                    index++; if(index%50==0 || index==rows.size())progress("upload",line,index,rows.size());
                }
                double uploadSeconds=(System.nanoTime()-started)/1e9;
                var choices=Map.of("decisions",decisions);
                long previewStarted=System.nanoTime();
                var preview=request(route+"/submit?dryRun=true","POST",choices,null,false);
                var checked=waitJob(preview.path("id").asText(),line,true);
                if(checked.path("updated").asInt()!=rows.size())throw new AssertionError("Unexpected preview update count: "+checked);
                double previewSeconds=(System.nanoTime()-previewStarted)/1e9;
                long importStarted=System.nanoTime();
                var submission=request(route+"/submit?dryRun=false","POST",choices,null,false);
                var result=waitJob(submission.path("id").asText(),line,false);
                if(result.path("updated").asInt()!=rows.size() || result.path("added").asInt()!=0)throw new AssertionError("Unexpected committed update count");
                var batch=new LinkedHashMap<String,Object>();batch.put("line",line);batch.put("documents",rows.size());batch.put("uploadSeconds",uploadSeconds);
                batch.put("previewSeconds",previewSeconds);batch.put("importJobSeconds",(System.nanoTime()-importStarted)/1e9);batch.put("wholeFlowSeconds",(System.nanoTime()-started)/1e9);
                batch.put("jobId",submission.path("id").asText());batches.add(batch);save("http-batches.json",batches);
            }
            {
                progress("next-session-check","std",0,1);
                long start=System.nanoTime();
                var session=request("import-sessions?line=std","POST",Map.of("documents",List.of(
                        Map.of("filename","capacity-check-empty.json","size",0,"last_modified",0))),null,false);
                double createSeconds=(System.nanoTime()-start)/1e9;
                request("import-sessions/"+session.path("id").asText(),"DELETE",null,null,false);
                save("next-session-check.json",Map.of("verified",true,"createSeconds",createSeconds));
            }
            RUNNING.set(false);for(var future:futures)future.get(120,TimeUnit.SECONDS);
            if(!ERRORS.isEmpty())throw new AssertionError("Concurrent HTTP failures: "+ERRORS);
            for(String view:List.of("raw","mapped"))if(get("stats?view="+view,true).path("documents").asInt()!=expected)throw new AssertionError("Final corpus differs");
            var result=new LinkedHashMap<String,Object>();result.put("verified",true);result.put("documents",expected);result.put("batches",batches);
            result.put("seconds",(System.nanoTime()-overall)/1e9);result.put("readerRequests",REQUESTS.get());result.put("versionRetries",RETRIES.get());
            result.put("readerErrors",ERRORS);result.put("readerMaxLatencyMillis",MAX_LATENCY.get());result.put("publishedReadVersions",REVISIONS);
            result.put("longestSnapshotRefreshingMillis",MAX_REFRESH_WINDOW.get());
            result.put("resumedOnlyStd",onlyStd);
            result.put("restoredStdForLockRegression",restoreStd);
            save("http-result.json",result);progress("complete","all",expected,expected);
        } catch(Throwable failure) {
            save("http-failure.json",Map.of("error",failure.toString(),"lastRequest",lastRequest,"batches",batches,
                    "readerErrors",ERRORS,"readerRequests",REQUESTS.get(),"versionRetries",RETRIES.get(),
                    "readerMaxLatencyMillis",MAX_LATENCY.get(),"longestSnapshotRefreshingMillis",MAX_REFRESH_WINDOW.get(),
                    "publishedReadVersions",REVISIONS));throw failure;
        } finally {RUNNING.set(false);readers.shutdownNow();}
    }
}
