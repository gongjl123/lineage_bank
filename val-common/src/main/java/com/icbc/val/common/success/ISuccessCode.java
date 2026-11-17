package com.icbc.val.common.success;

public interface ISuccessCode {
    /**
     * 成功状态码固定, 为字符串 “0”
     */
    public static final String SUCCESS_CODE = "0";

    /**
     * 成功信息描述
     * @return
     */
    String getDesc();

    /**
     *
     * @return 成功状态码固定, 为字符串 “0”
     */
    default String getCode() {
        return SUCCESS_CODE;
    }
}
