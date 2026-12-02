package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Flush;
import org.apache.ibatis.executor.BatchResult;

public interface LineageHistoryWriteMapper {
    record Origin(String application, String line, String schema) {}
    record FileEntry(int item, String name, long size, String digest, Origin origin, String action) {}

    void createBatch(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("started") Object started,
            @Param("actor") String actor, @Param("total") Object total);
    void archiveFile(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("file") FileEntry file);
    void markDuplicates(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    void setApplication(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("owner") String owner);
    void copyOriginal(@Param("tables") LineageImportHistoryTables tables, @Param("digest") String digest, @Param("key") String key);
    List<String> missingOriginals(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    void stageMove(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("line") Object line,
            @Param("actor") String actor, @Param("owner") Object owner, @Param("source") String source);
    void applyMoves(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("updated") long updated);
    void clearMoves(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    void finishBatch(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("status") String status,
            @Param("error") String error, @Param("summary") String summary);
    List<Map<String, Object>> fileOutcomes(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    void setOutcome(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job, @Param("item") Object item, @Param("outcome") String outcome);
    void linkDocuments(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    void setOriginalSchemas(@Param("tables") LineageImportHistoryTables tables, @Param("job") String job);
    @Flush
    List<BatchResult> flush();
}
