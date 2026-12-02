import com.icbc.val.infrastructure.lineage.workspace.LineageSqliteWorkCollections;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;

/** Isolated hot-path diagnostic, not an end-to-end import performance claim. */
public final class WorkspaceSpeedProbe {
    public static void main(String[] args)throws Exception {
        int count=Integer.parseInt(args[1]);Map<String,Object> result=new LinkedHashMap<>();
        try(var workspace=new LineageSqliteWorkCollections(Path.of(args[0]),2L*1024*1024*1024,1024*1024,256)) {
            Map<String,Object> index=workspace.map(false,true);long start=System.nanoTime();
            for(int i=count-1;i>=0;i--)index.put(String.format(Locale.ROOT,"node-%08d",i),Map.of("id",i,"name","field-"+i));
            result.put("insertSeconds",(System.nanoTime()-start)/1e9);start=System.nanoTime();
            long sum=0;
            for(int pass=0;pass<3;pass++) {
                String prior="";int rows=0;
                for(var entry:index.entrySet()) {
                    if(prior.compareTo(entry.getKey())>=0)throw new AssertionError("Unstable page order");
                    prior=entry.getKey();sum+=((Number)((Map<?,?>)entry.getValue()).get("id")).longValue();rows++;
                }
                if(rows!=count)throw new AssertionError("Missing page");
            }
            if(sum!=3L*count*(count-1)/2)throw new AssertionError("Lost values");
            result.put("scanSeconds",(System.nanoTime()-start)/1e9);start=System.nanoTime();
            Map<String,List<Integer>> nested=workspace.map(true,false);
            for(int i=0;i<count/5;i++) {
                List<Integer> values=nested.computeIfAbsent("group-"+i,x->new ArrayList<>());
                for(int n=0;n<6;n++)values.add(n);
            }
            long nestedSum=0;for(var values:nested.values())for(int value:values)nestedSum+=value;
            if(nestedSum!=(count/5)*15L)throw new AssertionError("Lost reference");
            result.put("nestedSeconds",(System.nanoTime()-start)/1e9);
            result.put("statistics",workspace.statistics());result.put("verified",true);
        }
        System.out.println(new ObjectMapper().writeValueAsString(result));
    }
}
