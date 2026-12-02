import com.fasterxml.jackson.databind.ObjectMapper;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.io.*;
import java.util.zip.GZIPOutputStream;

/** Bounded, read-only compressed export for local strict SQLite comparison tools. */
public final class GaussBudgetAuditExport {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final List<String> TABLES=List.of("documents","payloads","entities","derivations","relations","issues",
        "query_nodes","query_edges","query_aliases","query_records","data_state","query_state");
    private static String q(String value){if(!value.matches("[A-Za-z_][A-Za-z0-9_]*"))throw new IllegalArgumentException();return '"'+value+'"';}
    private static void save(Path p,Object value)throws Exception{
        Path temp=p.resolveSibling(p.getFileName()+".tmp");Files.writeString(temp,JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
        Files.move(temp,p,StandardCopyOption.REPLACE_EXISTING);
    }
    public static void main(String[] args)throws Exception{
        Path fixture=Path.of(args[0]),run=Path.of(args[1]);var config=JSON.readTree(Files.readString(Path.of("/jdbc.json")));
        if(!config.path("url").asText().equals("jdbc:postgresql://127.0.0.1:5432/lineage_budget"))throw new AssertionError("Owned database only");
        Path output=run.resolve("tables.jsonl.gz");if(Files.exists(output))throw new AssertionError("Audit export must be new");
        var ro=new SQLiteConfig();ro.setReadOnly(true);var source=new SQLiteDataSource(ro);source.setUrl("jdbc:sqlite:"+fixture.resolve("source.sqlite3"));
        Class.forName("org.postgresql.Driver");
        try(var baseline=source.getConnection();var pg=DriverManager.getConnection(
                config.path("url").asText()+"?ApplicationName=lineage-budget-audit",config.path("username").asText(),config.path("password").asText());
            var gzip=new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(output)),65536);
            var json=JSON.getFactory().createGenerator(gzip)){
            pg.setReadOnly(true);pg.setAutoCommit(false);pg.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            json.setRootValueSeparator(null);var counts=new LinkedHashMap<String,Long>();
            for(String table:TABLES){
                var names=new ArrayList<String>();var types=new ArrayList<String>();
                try(var s=baseline.createStatement();var rows=s.executeQuery("PRAGMA table_info("+q("lineage_"+table)+")")){
                    while(rows.next()){names.add(rows.getString("name"));types.add(rows.getString("type"));}
                }
                if(names.isEmpty())throw new AssertionError("Missing reference columns");
                json.writeRaw(JSON.writeValueAsString(Map.of("table",table,"columns",names,"types",types)));json.writeRaw('\n');
                String fields=String.join(",",names.stream().map(GaussBudgetAuditExport::q).toList());long count=0;
                try(var select=pg.createStatement()){
                    select.setFetchSize(128);
                    try(var rows=select.executeQuery("SELECT "+fields+" FROM lineage_budget."+q("lineage_"+table))){
                        while(rows.next()){
                            json.writeStartArray();
                            for(int index=0;index<names.size();index++){
                                if(types.get(index).equals("BLOB")){byte[] value=rows.getBytes(index+1);if(value==null)json.writeNull();else json.writeBinary(value);}
                                else if(types.get(index).contains("INT")){long value=rows.getLong(index+1);if(rows.wasNull())json.writeNull();else json.writeNumber(value);}
                                else{String value=rows.getString(index+1);if(value==null)json.writeNull();else json.writeString(value);}
                            }
                            json.writeEndArray();json.writeRaw('\n');count++;
                            if(count%10000==0)save(run.resolve("export-progress.json"),Map.of("table",table,"rows",count,"timeMillis",System.currentTimeMillis()));
                        }
                    }
                }
                counts.put(table,count);save(run.resolve("export-progress.json"),Map.of("table",table,"rows",count,"timeMillis",System.currentTimeMillis()));
            }
            var orphans=new LinkedHashMap<String,Long>();
            for(String[] reference:List.of(new String[]{"documents","original_key","payloads","key"},new String[]{"documents","normalized_key","payloads","key"},
                    new String[]{"entities","parent_id","entities","id"},new String[]{"derivations","document_id","documents","id"},
                    new String[]{"derivations","target","entities","id"},new String[]{"relations","document_id","documents","id"},
                    new String[]{"relations","derivation_id","derivations","id"},new String[]{"relations","source","entities","id"},new String[]{"relations","target","entities","id"})){
                String query="SELECT count(*) FROM lineage_budget."+q("lineage_"+reference[0])+" c LEFT JOIN lineage_budget."+q("lineage_"+reference[2])+" p ON c."+q(reference[1])+"=p."+q(reference[3])+" WHERE c."+q(reference[1])+" IS NOT NULL AND p."+q(reference[3])+" IS NULL";
                try(var s=pg.createStatement();var row=s.executeQuery(query)){row.next();long count=row.getLong(1);orphans.put(reference[0]+"."+reference[1],count);if(count!=0)throw new AssertionError("Foreign key orphan");}
            }
            pg.rollback();save(run.resolve("export-result.json"),Map.of("verified",true,"readOnlySource",true,"rowCounts",counts,"sourceForeignKeyOrphans",orphans,
                "scope","Read-only full-table JSONL gzip export, BLOB base64; source relations checked separately; local reconstruction and parity pending"));
        }
    }
}
