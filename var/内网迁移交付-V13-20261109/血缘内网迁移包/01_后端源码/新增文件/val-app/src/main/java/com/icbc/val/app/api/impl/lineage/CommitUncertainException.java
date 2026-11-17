package com.icbc.val.app.api.impl.lineage;

/** 写入响应丢失，且暂时无法查明持久化发布结果；此时不能直接认定失败或重做写入。 */
public final class CommitUncertainException extends IllegalStateException {
    public CommitUncertainException(String operationId, Throwable cause) {
        super("提交状态暂时无法核实，请查询任务或刷新数据后再操作。操作编号：" + operationId, cause);
    }
}
