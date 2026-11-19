package com.icbc.val.domain.model.lineage;

/** 发布输入规模：文档数、正文字节数、派生数和关系数；累计时检查整数溢出。 */
public record LineagePublicationSizeDO(
        long documents, long payloadBytes, long derivations, long relations) {
    public LineagePublicationSizeDO {
        if (documents < 0 || payloadBytes < 0 || derivations < 0 || relations < 0) {
            throw new IllegalArgumentException("发布输入规模无效");
        }
    }

    public LineagePublicationSizeDO plus(LineagePublicationSizeDO other) {
        return new LineagePublicationSizeDO(
                Math.addExact(documents, other.documents),
                Math.addExact(payloadBytes, other.payloadBytes),
                Math.addExact(derivations, other.derivations),
                Math.addExact(relations, other.relations));
    }
}
