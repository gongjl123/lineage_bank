import com.fasterxml.jackson.databind.ObjectMapper;
import jdk.jfr.consumer.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/** Bounded streaming summary of JFR allocation samples, not exact allocated bytes or retained heap. */
public final class AllocationSummary {
    private static List<Map<String,Object>> top(Map<String,long[]> source) {
        return source.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<String,long[]> e)->e.getValue()[0]).reversed())
                .limit(30).map(e->Map.<String,Object>of("key",e.getKey(),"estimated_bytes",e.getValue()[0],"samples",e.getValue()[1])).toList();
    }
    private static void add(Map<String,long[]> values,String key,long weight) {
        long[] v=values.computeIfAbsent(key,k->new long[2]); v[0]+=weight; v[1]++;
    }
    public static void main(String[] args) throws Exception {
        Path file=Path.of(args[0]); TreeMap<Instant,String> phases=new TreeMap<>(); Instant complete=null;
        try(RecordingFile recording=new RecordingFile(file)) {
            while(recording.hasMoreEvents()) {
                RecordedEvent e=recording.readEvent();
                if(e.getEventType().getName().equals("lineage.MemoryPhase")) {
                    String phase=e.getString("phase"); phases.put(e.getStartTime(),phase);
                    if(phase.equals("complete")) complete=e.getStartTime();
                }
            }
        }
        boolean partial=complete==null;
        if(partial) {
            if(args.length<3 || !args[2].equals("--partial")) throw new IllegalStateException("Missing completed workload phase");
            complete=Instant.MAX;
        }
        Map<String,long[]> classes=new HashMap<>(),sites=new HashMap<>(),stageWeights=new HashMap<>(),threadWeights=new HashMap<>();
        Map<String,Map<String,long[]>> byStage=new TreeMap<>(); long bytes=0,samples=0;
        try(RecordingFile recording=new RecordingFile(file)) {
            while(recording.hasMoreEvents()) {
                RecordedEvent e=recording.readEvent();
                if(!e.getEventType().getName().equals("jdk.ObjectAllocationSample") || e.getStartTime().isAfter(complete)) continue;
                long weight=e.getLong("weight"); String allocated=e.getClass("objectClass").getName();
                var phase=phases.floorEntry(e.getStartTime()); String stage=phase==null?"startup":phase.getValue();
                String site="<external>"; RecordedStackTrace stack=e.getStackTrace();
                if(stack!=null) for(RecordedFrame frame:stack.getFrames()) {
                    String type=frame.getMethod().getType().getName();
                    if(type.startsWith("com.icbc.val.")) {site=type+"."+frame.getMethod().getName()+":"+frame.getLineNumber();break;}
                }
                add(classes,allocated,weight); add(sites,site,weight); add(stageWeights,stage,weight);
                RecordedThread thread=e.getThread(); add(threadWeights,thread==null?"<unknown>":thread.getJavaName(),weight);
                add(byStage.computeIfAbsent(stage,k->new HashMap<>()),site+" -> "+allocated,weight);
                bytes+=weight; samples++;
            }
        }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("scope","JFR sampled allocation weights through MemoryPhase=complete; excludes post-workload canonical fingerprints; estimates are statistical, not exact byte counts, retained heap or production latency");
        result.put("estimated_allocation_bytes",bytes); result.put("samples",samples);
        result.put("partial_recording",partial);
        result.put("top_classes",top(classes)); result.put("top_application_sites",top(sites)); result.put("phase_weights",top(stageWeights));
        result.put("thread_weights",top(threadWeights));
        Map<String,Object> stageSites=new TreeMap<>(); byStage.forEach((k,v)->stageSites.put(k,top(v))); result.put("phase_top_sites",stageSites);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of(args[1]).toFile(),result);
        System.out.println("ALLOCATION_SAMPLES="+samples+" ESTIMATED_BYTES="+bytes);
    }
}
