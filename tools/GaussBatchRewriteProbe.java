package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import java.math.BigInteger;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Isolated sampled projection-write experiment, never an HTTP performance result. */
public final class GaussBatchRewriteProbe {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String SCHEMA="lineage_batch_probe_20261106";
    private static final String FIELDS="id,view_name,kind,ordinal,source,target,source_parent,target_parent,code,severity,search_text,detail";
    private static final BigInteger MOD=BigInteger.ONE.shiftLeft(256);
    private static final class Digest {
        private final MessageDigest sha;
        private BigInteger sum=BigInteger.ZERO;
        private long count;
        private Digest()throws Exception{sha=MessageDigest.getInstance("SHA-256");}
        void add(Object[] row)throws Exception{sum=sum.add(new BigInteger(1,sha.digest(JSON.writeValueAsBytes(row)))).mod(MOD);count++;}
        Map<String,Object> value(){return Map.of("rows",count,"rowMultisetSha256Sum",String.format("%064x",sum));}
    }
    private static Object[] values(ResultSet row)throws Exception{
        Object[] values=new Object[12];
        for(int index=0;index<12;index++)values[index]=index==3?Math.toIntExact(row.getLong(index+1)):row.getString(index+1);
        return values;
    }
    private static void save(Path p,Object value)throws Exception{
        Path temp=p.resolveSibling(p.getFileName()+".tmp");Files.writeString(temp,JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
        Files.move(temp,p,StandardCopyOption.REPLACE_EXISTING);
    }
    public static void main(String[] args)throws Exception{
        Path fixture=Path.of(args[0]),out=Path.of(args[1]);var secret=JSON.readTree(Files.readString(Path.of("/jdbc.json")));
        String url=secret.path("url").asText();
        if(!url.equals("jdbc:postgresql://127.0.0.1:5432/lineage_budget"))throw new AssertionError("Owned database only");
        String user=secret.path("username").asText(),password=secret.path("password").asText();
        if(!user.equals("lineage_probe"))throw new AssertionError("Owned role only");
        var config=new SQLiteConfig();config.setReadOnly(true);var source=new SQLiteDataSource(config);
        source.setUrl("jdbc:sqlite:"+fixture.resolve("source.sqlite3"));
        var results=new ArrayList<Map<String,Object>>();
        try(var sqlite=source.getConnection();var setup=DriverManager.getConnection(url,user,password)){
            try(var s=setup.createStatement()){
                s.execute("CREATE SCHEMA "+SCHEMA); // Existing schema is never overwritten.
            }
            var groups=new ArrayList<String[]>();
            try(var s=sqlite.createStatement();var rows=s.executeQuery("SELECT DISTINCT view_name,kind FROM lineage_query_records ORDER BY view_name,kind")){
                while(rows.next())groups.add(new String[]{rows.getString(1),rows.getString(2)});
            }
            int number=0;
            for(boolean rewrite:new boolean[]{false,true,true,false}){
                String table=SCHEMA+".round_"+(++number);
                try(var pg=DriverManager.getConnection(url+"?ApplicationName=lineage-batch-probe&reWriteBatchedInserts="+rewrite,user,password)){
                    if(pg.unwrap(org.postgresql.core.BaseConnection.class).getQueryExecutor().isReWriteBatchedInsertsEnabled()!=rewrite)
                        throw new AssertionError("Driver rewrite configuration did not take effect");
                    try(var s=pg.createStatement()){
                        s.execute("CREATE TABLE "+table+" (LIKE lineage_budget.lineage_query_records INCLUDING ALL)");
                        try(var rows=s.executeQuery("SELECT count(*) FROM pg_indexes WHERE schemaname='"+SCHEMA+"' AND tablename='round_"+number+"'")){
                            rows.next();if(rows.getInt(1)!=9)throw new AssertionError("Expected primary plus eight secondary indexes");
                        }
                    }
                    String insert="INSERT INTO "+table+"("+FIELDS+") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";
                    pg.setAutoCommit(false);var expected=new Digest();var groupCounts=new LinkedHashMap<String,Long>();Object[] first=null,second=null;
                    long start=System.nanoTime();
                    try(var batch=new BoundedJdbcBatch(pg.prepareStatement(insert))){
                        for(String[] group:groups){
                            long count=0;
                            try(var select=sqlite.prepareStatement("SELECT "+FIELDS+" FROM lineage_query_records WHERE view_name=? AND kind=? ORDER BY ordinal LIMIT 1000")){
                                select.setString(1,group[0]);select.setString(2,group[1]);
                                try(var rows=select.executeQuery()){
                                    while(rows.next()){
                                        Object[] values=values(rows);if(first==null)first=values.clone();else if(second==null)second=values.clone();
                                        batch.add(values);expected.add(values);count++;
                                    }
                                }
                            }
                            groupCounts.put(group[0]+":"+group[1],count);
                        }
                        batch.flush();
                    }
                    long beforeCommit=System.nanoTime();pg.commit();double seconds=(System.nanoTime()-start)/1e9;
                    double writesSeconds=(beforeCommit-start)/1e9;var actual=new Digest();
                    try(var s=pg.createStatement()){
                        s.setFetchSize(128);
                        try(var rows=s.executeQuery("SELECT "+FIELDS+" FROM "+table)){while(rows.next())actual.add(values(rows));}
                    }
                    pg.rollback();if(!expected.value().equals(actual.value()))throw new AssertionError("Content mismatch");
                    if(first==null||second==null)throw new AssertionError("Insufficient rollback fixture");
                    try(var s=pg.createStatement()){s.execute("TRUNCATE TABLE "+table);}pg.commit();
                    boolean failed=false;
                    try(var batch=new BoundedJdbcBatch(pg.prepareStatement(insert))){
                        batch.add(first);batch.flush();batch.add(second);batch.add(first);batch.flush();
                    }catch(SQLException duplicate){failed=true;}finally{pg.rollback();}
                    if(!failed)throw new AssertionError("Duplicate key unexpectedly accepted");
                    try(var s=pg.createStatement();var rows=s.executeQuery("SELECT count(*) FROM "+table)){
                        rows.next();if(rows.getLong(1)!=0)throw new AssertionError("Rollback failed");
                    }
                    pg.rollback();
                    var result=new LinkedHashMap<String,Object>();result.put("round",number);result.put("rewrite",rewrite);
                    result.put("secondsIncludingCommit",seconds);result.put("writeSeconds",writesSeconds);
                    result.put("exactContent",actual.value());result.put("groups",groupCounts);result.put("rollbackVerified",true);
                    result.put("driver",pg.getMetaData().getDriverName()+" "+pg.getMetaData().getDriverVersion());
                    results.add(result);save(out.resolve("probe-rounds.json"),results);
                    try(var s=pg.createStatement()){s.execute("DROP TABLE "+table);}pg.commit();
                }
            }
            try(var s=setup.createStatement()){s.execute("DROP SCHEMA "+SCHEMA);}
        }
        save(out.resolve("probe-result.json"),Map.of("verified",true,"rounds",results,
            "scope","Up to 1000 real records per view/kind, same nine indexes, sequential ABBA order, bounded production JDBC batch, no HTTP readers; not full-import timing",
            "businessDatabaseWrites",false,"productionConfigurationChanged",false));
    }
}
