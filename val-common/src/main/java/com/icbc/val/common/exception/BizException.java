package com.icbc.val.common.exception;


import com.icbc.val.common.error.IErrorCode;

/**
 * 运行时业务异常类
 */
public class BizException extends RuntimeException {
    /**
     * 错误码
     */
    private String code;

    /**
     * 错误描述
     */
    private String desc;

    public String getCode() {
        return code;
    }

    public String getDesc() {
        return desc;
    }

    public BizException(String code, String desc) {
        super(desc);
        this.code = code;
        this.desc = desc;
    }

    public BizException(IErrorCode errorCode) {
        super(errorCode.getDesc());
        this.code = errorCode.getCode();
        this.desc = errorCode.getDesc();
    }

    public BizException(IErrorCode errorCode, String desc) {
        super((desc == null || "".equals(desc)) ? errorCode.getDesc() : desc);
        this.code = errorCode.getCode();
        this.desc = (desc == null || "".equals(desc)) ? errorCode.getDesc() : desc;
    }
}
