package com.icbc.val.domain.model.lineage.exception;

/** 查询要求的发布版本与数据库一致性视图不同，调用方需要重试。 */
public class LineageReadVersionException extends RuntimeException {
    public LineageReadVersionException() {
        super("血缘发布版本已变化，请重新查询");
    }
}
