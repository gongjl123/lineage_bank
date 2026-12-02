"""Build test-only class overlays; application sources and runtime JAR stay untouched.

Both variants log the same base-write/query-write boundaries. The compact variant
changes only the base projection differ, preserving document/issue processing,
the repository transaction, publication identity and the complete graph pipeline.
"""
from pathlib import Path


def replace_once(text, old, new):
    if text.count(old) != 1:
        raise ValueError("Overlay source no longer matches the reviewed integration point: " + old[:100])
    return text.replace(old, new, 1)


def prepare(root, directory, compact):
    root, directory = Path(root), Path(directory)
    directory.mkdir(parents=True, exist_ok=False)
    infrastructure = root / "val-infrastructure/src/main/java/com/icbc/val/infrastructure/lineage/repository/impl"
    query = (infrastructure / "LineageQueryProjectionWriter.java").read_text(encoding="utf-8")
    query = replace_once(query,
        "void write(MappedLineageGraph projection,DatabaseRevision revision,Runnable checkpoint) throws SQLException,JsonProcessingException {",
        "void write(MappedLineageGraph projection,DatabaseRevision revision,Runnable checkpoint) throws SQLException,JsonProcessingException {\n"
        "        long rehearsalStarted=System.nanoTime();")
    query = replace_once(query,
        "            statement.executeUpdate();\n        }\n    }\n}",
        "            statement.executeUpdate();\n        }\n"
        "        System.out.println(\"IMPORT_STAGE query-projection ms=\"+(System.nanoTime()-rehearsalStarted)/1_000_000L);\n    }\n}")
    (directory / "LineageQueryProjectionWriter.java").write_text(query, encoding="utf-8")

    writer = (infrastructure / "IncrementalProjectionWriter.java").read_text(encoding="utf-8")
    signature = "            throws SQLException, JsonProcessingException {\n        Map<String, List<String>> oldDocuments = documents();"
    if not compact:
        writer = replace_once(writer, signature,
            "            throws SQLException, JsonProcessingException {\n        long rehearsalStarted=System.nanoTime();\n"
            "        Map<String, List<String>> oldDocuments = documents();")
    else:
        writer = replace_once(writer, signature,
            """            throws SQLException, JsonProcessingException {
        long rehearsalStarted=System.nanoTime();
        String proofPath=System.getProperty("lineage.rehearsal.stage-root");
        if(proofPath==null || serverDigest)throw new IllegalStateException("Compact overlay requires an isolated SQLite rehearsal");
        try {
        var proofRoot=java.nio.file.Path.of(proofPath).toAbsolutePath().normalize();
        java.nio.file.Files.createDirectories(proofRoot);
        var own=java.nio.file.Files.createTempDirectory(proofRoot,"projection-");
        try(var rehearsalStage=new FullImportProjectionStage(own.resolve("stage.sqlite3"),json,
                8L*1024*1024*1024,16*1024*1024,table,
                count->{completed+=count;progress.accept(new ImportProgress("writing",completed,total,"",message));},
                ()->{if(Thread.currentThread().isInterrupted())throw new IllegalStateException("Rehearsal interrupted");})) {
        Map<String, List<String>> oldDocuments = documents();""")
        old = """        Diff entities = diff("entities", "id,type,parent_id,detail", graph::streamEntityRecordsForStorage);
        Diff derivations = diff("derivations", "id,document_id,ordinal,target,detail", graph::streamDerivationRecordsForStorage);
        Diff relations = diff("relations", "id,document_id,derivation_id,source,target,source_ordinal,path,business_tag,detail",
                graph::streamRelationRecordsForStorage);"""
        writer = replace_once(writer, old,
            """        rehearsalStage.prepare("entities",connection,graph::streamEntityRecordsForStorage);
        rehearsalStage.prepare("derivations",connection,graph::streamDerivationRecordsForStorage);
        rehearsalStage.prepare("relations",connection,graph::streamRelationRecordsForStorage);""")
        writer = replace_once(writer, "total = entities.size() + derivations.size() + relations.size() + issues.added().size() + issues.removed().size()",
            "total = rehearsalStage.changeCount() + issues.added().size() + issues.removed().size()")
        writer = replace_once(writer, 'delete("relations", relations.removed());', 'rehearsalStage.remove(connection,"relations","");')
        writer = replace_once(writer, 'delete("derivations", derivations.removed());', 'rehearsalStage.remove(connection,"derivations","");')
        for name, stream in (("entities", "Entity"), ("derivations", "Derivation"), ("relations", "Relation")):
            writer = replace_once(writer, f'upsert({name}, graph::stream{stream}RecordsForStorage);',
                f'rehearsalStage.upsertRows(connection,"{name}");')
        writer = replace_once(writer,
            'delete("entities", entities.removed().stream().filter(id -> id.startsWith("column:")).toList());',
            'rehearsalStage.remove(connection,"entities"," AND id LIKE \'column:%\'");')
        writer = replace_once(writer,
            'delete("entities", entities.removed().stream().filter(id -> !id.startsWith("column:")).toList());',
            'rehearsalStage.remove(connection,"entities"," AND id NOT LIKE \'column:%\'");')
        writer = replace_once(writer, "        return completed;\n    }",
            """        System.out.println("COMPACT_STAGE "+json.writeValueAsString(rehearsalStage.statistics()));
        return completed;
        }
        } catch(SQLException | JsonProcessingException failure){throw failure;}
        catch(RuntimeException failure){throw failure;}
        catch(Exception failure){throw new SQLException("Isolated compact projection failed",failure);}
    }""")

        stage = (root / "tools/prototypes/CompactProjectionStage.java").read_text(encoding="utf-8")
        stage = stage.replace("CompactProjectionStage", "FullImportProjectionStage")
        stage = replace_once(stage, "    private final Connection work;",
            """    private final Connection work;
    private final Path ownedFile;
    private final java.util.function.Function<String,String> table;
    private final java.util.function.LongConsumer written;
    private final Runnable checkpoint;""")
        stage = replace_once(stage,
            "FullImportProjectionStage(Path file, ObjectMapper json, long maxDisk, int maxCharacters) throws Exception {",
            """FullImportProjectionStage(Path file, ObjectMapper json, long maxDisk, int maxCharacters,
            java.util.function.Function<String,String> table,java.util.function.LongConsumer written,Runnable checkpoint) throws Exception {
        this.ownedFile=file;this.table=table;this.written=written;this.checkpoint=checkpoint;""")
        stage = stage.replace('"SELECT id,detail FROM lineage_" + name + " ORDER BY id COLLATE BINARY"',
                              '"SELECT id,detail FROM " + table.apply(name) + " ORDER BY id COLLATE BINARY"')
        stage = stage.replace('"DELETE FROM lineage_"+name+" WHERE id=?"', '"DELETE FROM "+table.apply(name)+" WHERE id=?"')
        stage = stage.replace('"INSERT INTO lineage_"+name+"("', '"INSERT INTO "+table.apply(name)+"("')
        stage = stage.replace('"UPDATE lineage_"+name+" SET "', '"UPDATE "+table.apply(name)+" SET "')
        assert "FROM lineage_" not in stage and "INTO lineage_" not in stage
        stage = stage.replace('new BoundedJdbcBatch(target.prepareStatement("DELETE FROM "+table.apply(name)+" WHERE id=?"))',
                              'new BoundedJdbcBatch(target.prepareStatement("DELETE FROM "+table.apply(name)+" WHERE id=?"),null,written)')
        stage = replace_once(stage,
            'String.join(",",Collections.nCopies(fields.length,"?"))+")"));',
            'String.join(",",Collections.nCopies(fields.length,"?"))+")"),null,written);')
        stage = replace_once(stage,
            '" WHERE id=?"))) {', '" WHERE id=?"),null,written)) {')
        stage = replace_once(stage, "    Map<String,Long> apply(Connection target) throws Exception {",
            """    long changeCount()throws SQLException {
        sql("CREATE INDEX candidate_order ON new_rows(kind,ordinal)");
        try(var select=work.createStatement();var rows=select.executeQuery("SELECT count(*) FROM changes")) {
            statements++;rows.next();return rows.getLong(1);
        }
    }
    void remove(Connection target,String name,String filter)throws SQLException {delete(target,name,filter);}
    void upsertRows(Connection target,String name)throws Exception {upsert(target,name);}
    Map<String,Long> apply(Connection target) throws Exception {""")
        stage = replace_once(stage, "    private void checkDisk()throws SQLException {",
            "    private void checkDisk()throws SQLException {\n        checkpoint.run();")
        stage = replace_once(stage, "            if(peakBytes>maxDisk)",
            "            long sharedPeak=com.icbc.val.domain.model.lineage.LineageWorkContext.statistics().getOrDefault(\"peakDiskBytes\",0L);\n"
            "            if(peakBytes+sharedPeak>maxDisk)")
        stage = replace_once(stage,
            "@Override public void close()throws Exception {try {output.close();} finally {try {payload.close();} finally {work.close();}}}",
            """@Override public void close()throws Exception {
        try {output.close();} finally {try {payload.close();} finally {work.close();}}
        Files.deleteIfExists(ownedFile);Files.deleteIfExists(Path.of(ownedFile+".rows"));
        Files.deleteIfExists(ownedFile.getParent());
    }""")
        (directory / "FullImportProjectionStage.java").write_text(stage, encoding="utf-8")
    writer = replace_once(writer, "        if (completed != total) throw new IllegalStateException(\"Incremental write count mismatch\");",
        "        if (completed != total) throw new IllegalStateException(\"Incremental write count mismatch\");\n"
        "        System.out.println(\"IMPORT_STAGE basic-projection ms=\"+(System.nanoTime()-rehearsalStarted)/1_000_000L);")
    (directory / "IncrementalProjectionWriter.java").write_text(writer, encoding="utf-8")
    return sorted(directory.glob("*.java"))
