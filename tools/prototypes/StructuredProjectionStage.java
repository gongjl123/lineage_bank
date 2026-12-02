package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Experimental, task-private projection staging. Not wired into the application. */
final class StructuredProjectionStage implements AutoCloseable {
    static final List<String> TABLES = List.of("entities", "derivations", "relations");
    private final Connection work;
    private final ObjectMapper json;
    private final long maxDisk;
    private final int maxCharacters;
    private long rowStatements, statements, batches, sourceRows, peakBytes;

    StructuredProjectionStage(Path file, ObjectMapper json, long maxDisk, int maxCharacters) throws Exception {
        if (Files.exists(file) || maxDisk < 1 || maxCharacters < 1) throw new IllegalArgumentException("New bounded workspace required");
        this.json = json; this.maxDisk = maxDisk; this.maxCharacters = maxCharacters;
        work = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try {
            sql("PRAGMA journal_mode=OFF"); sql("PRAGMA synchronous=OFF");
            sql("PRAGMA cache_size=-8192"); sql("PRAGMA temp_store=FILE"); sql("PRAGMA mmap_size=0");
            sql("CREATE TABLE old_rows(kind TEXT NOT NULL,id TEXT NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(kind,id)) WITHOUT ROWID");
            sql("CREATE TABLE new_rows(kind TEXT NOT NULL,id TEXT NOT NULL,ordinal INTEGER NOT NULL,detail TEXT NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(kind,id)) WITHOUT ROWID");
            sql("CREATE TABLE changes(kind TEXT NOT NULL,id TEXT NOT NULL,op INTEGER NOT NULL,PRIMARY KEY(kind,id)) WITHOUT ROWID");
            work.setAutoCommit(false); checkDisk();
        } catch (Throwable failure) { work.close(); throw failure; }
    }

    void prepare(String name, Connection target, Supplier<Stream<Map<String,Object>>> source) throws Exception {
        requireTable(name);
        try (var old = batch("INSERT INTO old_rows VALUES (?,?,?)"); var select = target.createStatement();
             var rows = select.executeQuery("SELECT id,detail FROM lineage_" + name)) {
            statements++;
            while (rows.next()) old.add(name, rows.getString(1), digest(rows.getString(2)));
            old.flush();
        }
        try (var next = batch("INSERT INTO new_rows VALUES (?,?,?,?,?)"); var stream = source.get()) {
            var rows = stream.iterator(); long ordinal = 0;
            while (rows.hasNext()) {
                var row = rows.next();
                String detail = BoundedPublicationJson.write(json.writer(), row, maxCharacters);
                next.add(name, Objects.requireNonNull(row.get("id")), ordinal++, detail, digest(detail));
                if (++sourceRows > 2_000_000) throw new IllegalStateException("Prototype row limit exceeded");
            }
            next.flush();
        }
        try (var insert = work.prepareStatement("INSERT INTO changes SELECT n.kind,n.id,0 FROM new_rows n LEFT JOIN old_rows o ON o.kind=n.kind AND o.id=n.id WHERE n.kind=? AND o.id IS NULL")) {
            insert.setString(1,name); insert.executeUpdate(); statements++;
        }
        try (var insert = work.prepareStatement("INSERT INTO changes SELECT o.kind,o.id,2 FROM old_rows o LEFT JOIN new_rows n ON n.kind=o.kind AND n.id=o.id WHERE o.kind=? AND n.id IS NULL")) {
            insert.setString(1,name); insert.executeUpdate(); statements++;
        }
        // Preserve the existing JSON-tree equality contract, including array order and number types.
        try (var select = work.prepareStatement("SELECT n.id,n.detail FROM new_rows n JOIN old_rows o ON o.kind=n.kind AND o.id=n.id WHERE n.kind=? AND n.digest<>o.digest");
             var changes = batch("INSERT INTO changes VALUES (?,?,1)")) {
            select.setString(1,name); statements++;
            try (var rows = select.executeQuery()) {
                Map<String,String> pending = new LinkedHashMap<>(); long bytes = 0;
                while (rows.next()) {
                    String id = rows.getString(1), detail = rows.getString(2);
                    long size = 3L*detail.length()+2L*id.length()+128;
                    if (!pending.isEmpty() && (pending.size() >= BoundedJdbcBatch.MAX_ROWS || bytes+size > BoundedJdbcBatch.MAX_BYTES)) {
                        recheck(name,target,pending,changes); pending.clear(); bytes=0;
                    }
                    pending.put(id,detail); bytes+=size;
                }
                recheck(name,target,pending,changes); changes.flush();
            }
        }
        checkDisk();
    }

    private void recheck(String name, Connection target, Map<String,String> pending, StageBatch changes) throws Exception {
        if (pending.isEmpty()) return;
        String placeholders = String.join(",", Collections.nCopies(pending.size(),"?"));
        try (var select = target.prepareStatement("SELECT id,detail FROM lineage_"+name+" WHERE id IN ("+placeholders+")")) {
            int index=1,found=0; for(String id:pending.keySet()) select.setString(index++,id); statements++;
            try(var rows=select.executeQuery()) {
                while(rows.next()) {
                    found++; String id=rows.getString(1);
                    if(!json.readTree(rows.getString(2)).equals(json.readTree(pending.get(id)))) changes.add(name,id);
                }
            }
            if(found!=pending.size()) throw new IllegalStateException("Target changed while preparing stage");
        }
    }

    Map<String,Long> apply(Connection target) throws Exception {
        sql("CREATE INDEX candidate_order ON new_rows(kind,ordinal)");
        Map<String,Long> counts=new LinkedHashMap<>();
        try(var select=work.createStatement();var rows=select.executeQuery("SELECT op,count(*) FROM changes GROUP BY op")) {
            statements++; while(rows.next()) counts.put(List.of("added","updated","removed").get(rows.getInt(1)),rows.getLong(2));
        }
        delete(target,"relations",""); delete(target,"derivations","");
        for(String name:TABLES) upsert(target,name);
        delete(target,"entities"," AND id LIKE 'column:%'");
        delete(target,"entities"," AND id NOT LIKE 'column:%'");
        return counts;
    }

    private void delete(Connection target,String name,String filter) throws SQLException {
        try(var select=work.prepareStatement("SELECT id FROM changes WHERE kind=? AND op=2"+filter);
            var batch=new BoundedJdbcBatch(target.prepareStatement("DELETE FROM lineage_"+name+" WHERE id=?"))) {
            select.setString(1,name); statements++;
            try(var rows=select.executeQuery()){while(rows.next())batch.add(rows.getString(1));}
            batch.flush();
        }
    }

    private void upsert(Connection target,String name) throws Exception {
        String columns=columns(name); String[] fields=columns.split(",");
        String assignments=String.join(",",Arrays.stream(fields).skip(1).map(field->field+"=?").toList());
        try(var select=work.prepareStatement("SELECT n.detail,c.op FROM new_rows n JOIN changes c ON c.kind=n.kind AND c.id=n.id WHERE n.kind=? AND c.op<>2 ORDER BY n.ordinal");
            var inserts=new BoundedJdbcBatch(target.prepareStatement("INSERT INTO lineage_"+name+"("+columns+") VALUES ("+String.join(",",Collections.nCopies(fields.length,"?"))+")"));
            var updates=new BoundedJdbcBatch(target.prepareStatement("UPDATE lineage_"+name+" SET "+assignments+" WHERE id=?"))) {
            select.setString(1,name); statements++; boolean columnsStarted=false;
            try(var rows=select.executeQuery()) {
                while(rows.next()) {
                    String detail=rows.getString(1); Map<String,Object> row=json.readValue(detail,LinkedHashMap.class);
                    String id=String.valueOf(row.get("id"));
                    if(name.equals("entities")&&!columnsStarted&&id.startsWith("column:")) {
                        inserts.flush();updates.flush();columnsStarted=true;
                    }
                    Object[] values=values(name,row,detail);
                    if(rows.getInt(2)==0)inserts.add(values);
                    else {
                        Object[] update=new Object[values.length];System.arraycopy(values,1,update,0,values.length-1);update[values.length-1]=id;
                        updates.add(update);
                    }
                }
            }
            inserts.flush();updates.flush();
        }
    }

    static String columns(String name) {
        return switch(name) {
            case "entities"->"id,type,parent_id,detail";
            case "derivations"->"id,document_id,ordinal,target,detail";
            case "relations"->"id,document_id,derivation_id,source,target,source_ordinal,path,business_tag,detail";
            default->throw new IllegalArgumentException("Unknown projection table");
        };
    }
    static Object[] values(String name,Map<String,Object> row,String detail) {
        String id=text(row.get("id"));
        if(name.equals("entities"))return new Object[]{id,text(row.get("type")),nullable(row.get("parent_id")),detail};
        if(name.equals("derivations"))return new Object[]{id,text(row.get("document")),((Number)row.get("index")).intValue(),text(row.get("target")),detail};
        return new Object[]{id,text(row.get("document")),text(row.get("derivation_id")),text(row.get("source")),text(row.get("target")),
                ((Number)row.get("source_index")).intValue(),text(row.get("path")),LineageRepositoryImpl.businessTag(row),detail};
    }
    private static String text(Object value){return value==null?"":String.valueOf(value);}
    private static String nullable(Object value){return value==null||text(value).isBlank()?null:text(value);}
    private static void requireTable(String name){if(!TABLES.contains(name))throw new IllegalArgumentException("Unknown projection table");}
    private static String digest(String detail) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(detail.getBytes(StandardCharsets.UTF_8)));
    }
    private void sql(String sql) throws SQLException {try(var statement=work.createStatement()){statement.execute(sql);statements++;}}
    private StageBatch batch(String sql) throws SQLException {return new StageBatch(work.prepareStatement(sql));}
    private final class StageBatch implements AutoCloseable {
        private final PreparedStatement insert; private int rows; private long bytes;
        StageBatch(PreparedStatement insert){this.insert=insert;}
        void add(Object... values)throws SQLException {
            long size=64;for(Object value:values)size+=value instanceof String text?3L*text.length()+32:32;
            if(rows>0&&(rows>=BoundedJdbcBatch.MAX_ROWS||bytes+size>BoundedJdbcBatch.MAX_BYTES))flush();
            for(int i=0;i<values.length;i++)insert.setObject(i+1,values[i]);insert.addBatch();rows++;bytes+=size;
            if(bytes>=BoundedJdbcBatch.MAX_BYTES)flush();
        }
        void flush()throws SQLException {
            if(rows==0)return;insert.executeBatch();insert.clearBatch();insert.clearParameters();
            rowStatements+=rows;batches++;rows=0;bytes=0;checkDisk();
        }
        @Override public void close()throws SQLException {insert.close();}
    }
    private void checkDisk()throws SQLException {
        try(var statement=work.createStatement();var rows=statement.executeQuery("SELECT page_count*page_size FROM pragma_page_count(),pragma_page_size()")) {
            rows.next();peakBytes=Math.max(peakBytes,rows.getLong(1));
            if(peakBytes>maxDisk)throw new IllegalStateException("Prototype workspace disk limit exceeded");
        }
    }
    Map<String,Long> statistics()throws SQLException {
        checkDisk();return Map.of("inputRows",sourceRows,"rowStatements",rowStatements,"setAndReadStatements",statements,
                "batchExecutions",batches,"peakDiskBytes",peakBytes);
    }
    @Override public void close()throws SQLException {work.close();}
}
