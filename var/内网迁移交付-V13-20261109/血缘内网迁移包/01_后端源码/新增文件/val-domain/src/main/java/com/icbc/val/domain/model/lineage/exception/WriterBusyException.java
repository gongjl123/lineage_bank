package com.icbc.val.domain.model.lineage.exception;

public final class WriterBusyException extends IllegalStateException {
    public WriterBusyException() {
        super("已有实例正在处理数据变更，请稍后重试。");
    }
}
