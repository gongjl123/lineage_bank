package com.icbc.val.common.error;

/**
 * API返回码接口
 */
public interface IErrorCode {
    /**
     * 全局默认错误码
     */
    String DEFAULT_ERROR_CODE = "1";

    /**
     * 错误码code
     *
     * @return
     */
    String getCode();

    /**
     * 错误信息描述
     *
     * @return
     */
    String getDesc();
}
