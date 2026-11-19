package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;

/** 输入规模上限不等于 JVM 堆容量保证；实际容量须独立验收。 */
public record LineagePublicationLimitsDO(
        int maxDocuments,
        long maxPayloadBytes,
        long maxDerivations,
        long maxRelations,
        int maxCalculationSeconds) {
    public LineagePublicationLimitsDO {
        if (maxDocuments < 1
                || maxDocuments > 1000000
                || maxPayloadBytes < 1
                || maxPayloadBytes > 16L * 1024 * 1024 * 1024
                || maxDerivations < 1
                || maxDerivations > 10000000
                || maxRelations < 1
                || maxRelations > 20000000
                || maxCalculationSeconds < 1
                || maxCalculationSeconds > 3600) {
            throw new IllegalArgumentException("发布计算预算配置无效");
        }
    }

    public static LineagePublicationLimitsDO defaults() {
        return new LineagePublicationLimitsDO(5000, 536870912, 500000, 2000000, 3600);
    }

    public void require(LineagePublicationSizeDO size) {
        if (size.documents() > maxDocuments
                || size.payloadBytes() > maxPayloadBytes
                || size.derivations() > maxDerivations
                || size.relations() > maxRelations) {
            throw new LineagePublicationLimitException("本次发布输入超过文档、载荷或关系规模上限，请缩小批次或在容量验证后调整发布预算");
        }
    }
}
