package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 只保存测试提交的状态；事务、配额和版本竞争由仓储单测独立验证。 */
final class SharedRecordFixture {
    final Map<String, LineageSharedRecordDO> records = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    SharedRecordFixture(LineageRepository repository) {
        lenient()
                .when(repository.sharedRecord(anyString(), anyString()))
                .thenAnswer(call -> records.get(call.getArgument(0) + "/" + call.getArgument(1)));
        lenient()
                .when(
                        repository.createSharedRecord(
                                anyString(),
                                anyString(),
                                anyMap(),
                                anyBoolean(),
                                anyLong(),
                                any(LineageSharedRecordLimitsDO.class)))
                .thenAnswer(
                        call -> put(call.getArgument(0), call.getArgument(1), call.getArgument(2)));
        lenient()
                .when(
                        repository.updateSharedRecord(
                                any(), anyMap(), anyBoolean(), anyLong(), anyLong()))
                .thenAnswer(
                        call -> {
                            LineageSharedRecordDO previous = call.getArgument(0);
                            return put(previous.kind(), previous.id(), call.getArgument(1));
                        });
        lenient()
                .when(repository.deleteSharedRecord(any()))
                .thenAnswer(
                        call -> {
                            LineageSharedRecordDO record = call.getArgument(0);
                            return records.remove(record.kind() + "/" + record.id()) != null;
                        });
    }

    LineageSharedRecordDO put(String kind, String id, Map<String, Object> data) {
        long now = System.currentTimeMillis();
        LineageSharedRecordDO record =
                new LineageSharedRecordDO(
                        kind, id, sequence.incrementAndGet(), data, now, now + 3600000, now);
        records.put(kind + "/" + id, record);
        return record;
    }
}
