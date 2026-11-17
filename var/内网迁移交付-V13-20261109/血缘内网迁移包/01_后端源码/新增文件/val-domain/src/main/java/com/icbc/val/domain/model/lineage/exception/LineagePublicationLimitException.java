package com.icbc.val.domain.model.lineage.exception;

/** 发布准备超过显式规模或计算时限，不能退回无上限构图。 */
public class LineagePublicationLimitException extends RuntimeException {
    public LineagePublicationLimitException(String message) { super(message); }
}
