import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** HTTP workload plus bounded SQL-activity sampling outside the application cgroup. */
public final class GaussHttpBudgetClient {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static String category(String query){
        String sql=query.toLowerCase(Locale.ROOT).stripLeading();
        if(sql.startsWith("commit"))return "commit";
        if(sql.contains("lineage_shared_record")||sql.contains("lineage_write_coordination")||sql.contains("lineage_operation_publications"))return "coordination";
        boolean write=sql.startsWith("insert")||sql.startsWith("update")||sql.startsWith("delete");
        if(sql.contains("lineage_query_"))return write?"query-projection-write":"query-read";
        if(sql.contains("lineage_"))return write?"base-write":"base-read-or-compare";
        return "other";
    }
    public static void main(String[] args)throws Exception{
        var config=JSON.readTree(Files.readString(Path.of("/jdbc.json")));
        String url=config.path("url").asText();
        if(!url.equals("jdbc:postgresql://127.0.0.1:5432/lineage_budget"))throw new AssertionError("Owned database only");
        Path output=Path.of(args[1]);var running=new AtomicBoolean(true);var errors=new ArrayList<String>();
        var executor=Executors.newSingleThreadExecutor();
        var sampler=executor.submit(()->{
            try(var connection=DriverManager.getConnection(url+"?ApplicationName=lineage-budget-sampler",config.path("username").asText(),config.path("password").asText());
                var log=Files.newBufferedWriter(output.resolve("database-activity.jsonl"))){
                connection.setReadOnly(true);
                try(var statement=connection.createStatement()){
                    statement.setQueryTimeout(5);
                    while(running.get()){
                        var counts=new TreeMap<String,Integer>();
                        try(var rows=statement.executeQuery("SELECT state,query FROM pg_stat_activity WHERE datname=current_database() AND usename=current_user AND application_name='lineage-http-baseline'")){
                            while(rows.next())if("active".equals(rows.getString(1)))counts.merge(category(rows.getString(2)),1,Integer::sum);
                        }
                        log.write(JSON.writeValueAsString(Map.of("timeMillis",System.currentTimeMillis(),"activeSqlCategories",counts)));log.newLine();log.flush();
                        Thread.sleep(1000);
                    }
                }
            }catch(Exception failure){errors.add(failure.getClass().getName()+": "+failure.getMessage());}
        });
        try{ContainerHttpImportRehearsal.main(args);}
        finally{
            running.set(false);sampler.get(10,TimeUnit.SECONDS);executor.shutdownNow();
            Files.writeString(output.resolve("database-activity-result.json"),JSON.writeValueAsString(Map.of("samplingSucceeded",errors.isEmpty(),
                "errors",errors,"intervalMillis",1000,"scope","sampled active SQL categories, not exact method timers")));
        }
    }
}
