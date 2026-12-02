import com.fasterxml.jackson.databind.ObjectMapper;
import jdk.jfr.consumer.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/** Streaming query-phase samples; allocation weights are estimates, not retained memory. */
public final class SearchProfileSummary {
    private static void add(Map<String,long[]> totals,String key,long weight) {
        long[] value=totals.computeIfAbsent(key,k->new long[2]);value[0]+=weight;value[1]++;
    }
    private static List<Map<String,Object>> top(Map<String,long[]> totals) {
        return totals.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<String,long[]> e)->e.getValue()[0]).reversed())
                .limit(20).map(e->Map.<String,Object>of("site",e.getKey(),"weight",e.getValue()[0],"samples",e.getValue()[1])).toList();
    }
    public static void main(String[] args) throws Exception {
        Path file=Path.of(args[0]);TreeMap<Instant,String> phases=new TreeMap<>();
        try(RecordingFile recording=new RecordingFile(file)) {
            while(recording.hasMoreEvents()) {
                var event=recording.readEvent();String type=event.getEventType().getName();
                if(type.equals("lineage.SearchPhase"))phases.put(event.getStartTime(),event.getString("phase"));
                if(type.equals("jdk.InitialEnvironmentVariable")||type.equals("jdk.InitialSystemProperty"))
                    throw new IllegalStateException("Initial environment/system properties must not be recorded");
            }
        }
        if(phases.isEmpty())throw new IllegalStateException("No search phases");
        Map<String,Map<String,long[]>> allocations=new TreeMap<>(),cpu=new TreeMap<>();
        try(RecordingFile recording=new RecordingFile(file)) {
            while(recording.hasMoreEvents()) {
                var event=recording.readEvent();var phase=phases.floorEntry(event.getStartTime());
                if(phase==null||!phase.getValue().startsWith("measure:"))continue;
                String type=event.getEventType().getName();
                if(!type.equals("jdk.ObjectAllocationSample")&&!type.equals("jdk.ExecutionSample"))continue;
                String site="<external>";var trace=event.getStackTrace();
                if(trace!=null)for(var frame:trace.getFrames()) {
                    String owner=frame.getMethod().getType().getName();
                    if(owner.startsWith("com.icbc.val.")){site=owner+"."+frame.getMethod().getName()+":"+frame.getLineNumber();break;}
                }
                if(type.equals("jdk.ObjectAllocationSample")) {
                    add(allocations.computeIfAbsent(phase.getValue(),k->new HashMap<>()),site+" -> "+event.getClass("objectClass").getName(),event.getLong("weight"));
                }else add(cpu.computeIfAbsent(phase.getValue(),k->new HashMap<>()),site,1);
            }
        }
        Map<String,Object> result=new LinkedHashMap<>(),allocationTop=new TreeMap<>(),cpuTop=new TreeMap<>();
        allocations.forEach((k,v)->allocationTop.put(k,top(v)));cpu.forEach((k,v)->cpuTop.put(k,top(v)));
        result.put("allocation_phase_top_sites",allocationTop);result.put("execution_phase_top_sites",cpuTop);
        result.put("scope","JFR samples in fixed-count query phases only; allocation weights are statistical and not retained heap");
        result.put("initial_environment_and_system_properties_absent",true);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of(args[1]).toFile(),result);
    }
}
