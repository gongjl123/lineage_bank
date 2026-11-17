package com.icbc.val.domain.model.lineage.exception;

/** 局部查询达到资源预算，应缩小范围；禁止偷偷退化为全量加载。 */
public class LineageReadLimitException extends RuntimeException {
    public LineageReadLimitException(String message) {
        super(message);
    }
}
