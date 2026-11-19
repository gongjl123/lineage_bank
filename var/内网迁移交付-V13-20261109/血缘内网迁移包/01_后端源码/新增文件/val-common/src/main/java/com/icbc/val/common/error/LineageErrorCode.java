package com.icbc.val.common.error;

/** 稳定业务错误码；HTTP 数值独立保存，不依赖 Servlet 或 Spring 类型。 */
public enum LineageErrorCode implements IErrorCode {
    INVALID_REQUEST(400, "请求格式或参数不正确"),
    NOT_FOUND(404, "请求的数据不存在"),
    STATE_CONFLICT(409, "当前状态不允许执行该操作"),
    PAYLOAD_TOO_LARGE(413, "请求内容超过大小限制"),
    INVALID_DATA(422, "血缘数据不符合要求"),
    STORAGE_UNAVAILABLE(503, "数据库操作失败，请稍后重试"),
    INTERNAL_ERROR(500, "系统异常，请联系管理员");

    private final int status;
    private final String desc;

    LineageErrorCode(int status, String desc) {
        this.status = status;
        this.desc = desc;
    }

    public String getCode() {
        return "LINEAGE_" + name();
    }

    public String getDesc() {
        return desc;
    }

    public int getStatus() {
        return status;
    }
}
