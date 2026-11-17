package com.icbc.val.common.error;

public enum CommonErrorCode implements IErrorCode {
    SYSTEM_ERROR("-1", "系统处理错误!"),

    //    OP_SERVER_ERROR("F-CTP-000-027", "内部服务器异常"), // 实际没有被用到F-CTP-000-027 code, 内部错误使用CommonErrorCode。INTERNAL_SERVER_ERROR
    INTERNAL_SERVER_ERROR("500", "内部服务器异常");

    CommonErrorCode(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    private String code;

    private String desc;

    @Override
    public String getCode() {
        return this.code;
    }

    @Override
    public String getDesc() {
        return this.desc;
    }
}
