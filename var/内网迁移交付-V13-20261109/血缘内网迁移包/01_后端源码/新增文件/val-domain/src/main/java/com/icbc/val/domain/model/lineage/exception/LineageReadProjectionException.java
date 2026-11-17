package com.icbc.val.domain.model.lineage.exception;

/** 可选查询投影必须与当前已发布数据版本完全一致，否则不能据此返回查询结果。 */
public final class LineageReadProjectionException extends RuntimeException {
    public LineageReadProjectionException() {
        super("血缘查询投影尚未就绪或版本不一致，请完成同版本投影发布后重试");
    }
}
