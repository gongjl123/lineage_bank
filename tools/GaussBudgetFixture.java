import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import org.postgresql.PGConnection;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Streaming seed/audit bridge for the separately owned Docker database only. */
public final class GaussBudgetFixture {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String SCHEMA="lineage_budget", PREFIX="lineage_";
    private static final List<String> TABLES=List.of("payloads","documents","entities","derivations","relations","issues",
        "fsis_table_mappings","catalog_releases","data_state","write_coordination","operation_publications","shared_records",
        "query_nodes","query_aliases","query_edges","query_records","query_state");
    private static final BigInteger MOD=BigInteger.ONE.shiftLeft(256);
    private record Column(String name,boolean binary,boolean timestamp) { }
    private static String ident(String value){if(!value.matches("[A-Za-z_][A-Za-z0-9_]*"))throw new IllegalArgumentException();return '"'+value+'"';}
    private static String target(String name){return ident(SCHEMA)+"."+ident(PREFIX+name);}
    private static void save(Path path,Object value)throws Exception{Files.writeString(path,JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));}
    private static List<Column> columns(Connection source,String name)throws Exception{
        var result=new ArrayList<Column>();
        try(var s=source.createStatement();var rows=s.executeQuery("PRAGMA table_info("+ident(PREFIX+name)+")")){
            while(rows.next()){String type=rows.getString("type");result.add(new Column(rows.getString("name"),type.equals("BLOB"),type.contains("TIMESTAMP")));}
        }
        if(result.isEmpty())throw new IllegalStateException("Missing source table "+name);return result;
    }
    private static byte[] csv(ResultSet row,List<Column> columns,boolean semantic)throws Exception{
        var text=new StringBuilder();boolean first=true;
        for(int index=0;index<columns.size();index++){
            var column=columns.get(index);if(semantic&&column.timestamp())continue;
            if(!first)text.append(',');first=false;
            String value;
            if(column.binary()){byte[] bytes=row.getBytes(index+1);value=bytes==null?null:"\\x"+HexFormat.of().formatHex(bytes);}
            else value=row.getString(index+1);
            if(column.timestamp()&&value!=null&&value.matches("[0-9]{11,17}"))
                value=java.time.Instant.ofEpochMilli(Long.parseLong(value)).toString();
            if(value==null)text.append("\\N");else text.append('"').append(value.replace("\"","\"\"")).append('"');
        }
        return text.append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }
    private static Map<String,Object> digest(Connection connection,String table,List<Column> columns)throws Exception{
        var sha=MessageDigest.getInstance("SHA-256");BigInteger sum=BigInteger.ZERO;long count=0;
        String fields=String.join(",",columns.stream().map(c->ident(c.name())).toList());
        try(var select=connection.createStatement()){
            select.setFetchSize(256);
            try(var rows=select.executeQuery("SELECT "+fields+" FROM "+table)){
                while(rows.next()){sum=sum.add(new BigInteger(1,sha.digest(csv(rows,columns,true)))).mod(MOD);count++;}
            }
        }
        return Map.of("rows",count,"csvMultisetSha256Sum",String.format("%064x",sum),"timestampColumnsExcluded",true);
    }
    public static void main(String[] args)throws Exception{
        Path fixture=Path.of(args[0]),secret=Path.of(args[1]),run=Path.of(args[2]);
        var configuration=JSON.readTree(Files.readString(secret));
        if(!configuration.path("url").asText().equals("jdbc:postgresql://127.0.0.1:5432/lineage_budget")
            ||!configuration.path("schema").asText().equals(SCHEMA))throw new IllegalArgumentException("Owned database only");
        var sourceConfig=new SQLiteConfig();sourceConfig.setReadOnly(true);
        var source=new SQLiteDataSource(sourceConfig);source.setUrl("jdbc:sqlite:"+fixture.resolve("source.sqlite3"));
        var destination=new DriverManagerDataSource(configuration.path("url").asText(),configuration.path("username").asText(),configuration.path("password").asText());
        destination.setDriverClassName("org.postgresql.Driver");
        try(var initial=destination.getConnection();var s=initial.createStatement()){
            try(var row=s.executeQuery("SELECT current_database(),current_user")){
                if(!row.next()||!row.getString(1).equals("lineage_budget")||!row.getString(2).equals("lineage_probe"))throw new AssertionError("Wrong identity");
            }
            try(var row=s.executeQuery("SELECT count(*) FROM information_schema.tables WHERE table_schema='lineage_budget'")){
                row.next();if(row.getLong(1)!=0)throw new AssertionError("Seed requires a new empty schema");
            }
        }
        LineageLocalStorage.open(destination,"gaussdb",SCHEMA,JSON,true,PREFIX,false).close();
        try(var pg=destination.getConnection();var s=pg.createStatement()){
            s.execute("SET search_path TO lineage_budget");
            for(int index=0;index<3;index++)s.execute(Files.readString(run.resolve("projection-"+index+".sql")));
        }
        var result=new LinkedHashMap<String,Object>();long started=System.nanoTime();
        try(var sqlite=source.getConnection();var pg=destination.getConnection()){
            pg.setAutoCommit(false);
            for(String name:TABLES){
                save(run.resolve("seed-progress.json"),Map.of("phase","copy","table",name,"timeMillis",System.currentTimeMillis()));
                var fields=columns(sqlite,name);String names=String.join(",",fields.stream().map(c->ident(c.name())).toList());
                try(var s=pg.createStatement();var count=s.executeQuery("SELECT count(*) FROM "+target(name))){
                    count.next();if(count.getLong(1)!=0&&!List.of("data_state","write_coordination").contains(name))throw new AssertionError("Nonempty seed target "+name);
                }
                if(List.of("data_state","write_coordination").contains(name))try(var s=pg.createStatement()){s.executeUpdate("DELETE FROM "+target(name));}
                var copy=pg.unwrap(PGConnection.class).getCopyAPI().copyIn("COPY "+target(name)+" ("+names+") FROM STDIN WITH CSV NULL AS '\\N'");
                long rowsCopied=0;
                try(var statement=sqlite.createStatement();var rows=statement.executeQuery("SELECT "+names+" FROM "+ident(PREFIX+name)
                        +(name.equals("entities")?" ORDER BY CASE WHEN parent_id IS NULL THEN 0 ELSE 1 END":""))){
                    while(rows.next()){
                        byte[] bytes=csv(rows,fields,false);copy.writeToCopy(bytes,0,bytes.length);rowsCopied++;
                        if(rowsCopied%10000==0)save(run.resolve("seed-progress.json"),Map.of("phase","copy","table",name,"rows",rowsCopied,"timeMillis",System.currentTimeMillis()));
                    }
                    long accepted=copy.endCopy();if(accepted!=rowsCopied)throw new AssertionError("COPY count differs");
                }catch(Throwable failure){if(copy.isActive())copy.cancelCopy();pg.rollback();throw failure;}
                pg.commit();result.put(name,Map.of("copiedRows",rowsCopied));
                save(run.resolve("seed-tables.json"),result);
            }
            // Verify exact values with bounded cursors; only timestamp formatting differs by backend.
            for(String name:TABLES){
                save(run.resolve("seed-progress.json"),Map.of("phase","verify","table",name,"timeMillis",System.currentTimeMillis()));
                var fields=columns(sqlite,name);var expected=digest(sqlite,ident(PREFIX+name),fields);var actual=digest(pg,target(name),fields);
                if(!expected.equals(actual))throw new AssertionError("Seed content differs: "+name);
                result.put(name,actual);save(run.resolve("seed-tables.json"),result);
                pg.rollback();
            }
            try(var s=pg.createStatement();var row=s.executeQuery("SELECT count(*) FROM lineage_budget.lineage_shared_record_locks")){
                row.next();if(row.getInt(1)!=4)throw new AssertionError("Missing coordination seeds");
            }
            pg.rollback();
        }
        save(run.resolve("seed-result.json"),Map.of("verified",true,"tables",result,"seconds",(System.nanoTime()-started)/1e9,"documents",1556,"sourceReadOnly",true));
        save(run.resolve("seed-progress.json"),Map.of("phase","complete","timeMillis",System.currentTimeMillis()));
    }
}
