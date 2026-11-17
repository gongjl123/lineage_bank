package com.icbc.val.common.exception;

/** 持久层访问失败；与数据校验问题区分，HTTP 层据此返回服务不可用并记录内部原因。 */
public class LineageStorageException extends RuntimeException {
    public LineageStorageException(String message, Throwable cause) {
        super(message, cause);
    }

    public LineageStorageException(String message) {
        super(message);
    }
}
