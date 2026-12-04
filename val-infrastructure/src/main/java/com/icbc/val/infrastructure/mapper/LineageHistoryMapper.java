package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.BatchFilter;
import com.icbc.val.domain.model.lineage.repository.LineageImportHistory.Original;
import com.icbc.val.infrastructure.entity.LineageImportHistoryTables;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface LineageHistoryMapper {
    List<Map<String, Object>> batches(@Param("tables") LineageImportHistoryTables tables, @Param("filter") BatchFilter filter,
            @Param("actorPattern") String actorPattern);
    List<Map<String, Object>> outcomes(@Param("tables") LineageImportHistoryTables tables, @Param("ids") Collection<?> ids);
    List<Map<String, Object>> owners(@Param("tables") LineageImportHistoryTables tables, @Param("ids") Collection<?> ids);
    int batchExists(@Param("tables") LineageImportHistoryTables tables, @Param("batch") String batch);
    Map<String, Object> totals(@Param("tables") LineageImportHistoryTables tables, @Param("batch") String batch, @Param("pattern") String pattern);
    List<Map<String, Object>> files(@Param("tables") LineageImportHistoryTables tables, @Param("batch") String batch, @Param("pattern") String pattern);
    List<Map<String, Object>> documents(@Param("tables") LineageImportHistoryTables tables, @Param("batch") String batch);
    List<Original> originals(@Param("tables") LineageImportHistoryTables tables, @Param("batch") String batch,
            @Param("pattern") String pattern, @Param("item") Integer item);
    record OriginalBlock(byte[] content) {
    }

    OriginalBlock block(@Param("tables") LineageImportHistoryTables tables, @Param("digest") String digest, @Param("start") int start, @Param("size") int size);
}
