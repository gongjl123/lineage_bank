package com.icbc.val.domain.model.lineage;

import java.time.Instant;

/** 本批次处理统计，用于生成结果报告和恢复信息；此对象不代表独立的批次数据库写入。 */
public record ImportBatch(
        String id,
        int changed,
        int unchanged,
        int inputCount,
        long elapsedMillis,
        Instant createdAt) {
}
