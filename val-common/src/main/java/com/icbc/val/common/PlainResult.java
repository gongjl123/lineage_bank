package com.icbc.val.common;



import com.icbc.val.common.error.CommonErrorCode;
import com.icbc.val.common.error.IErrorCode;
import com.icbc.val.common.exception.BizException;
import com.icbc.val.common.success.CommonSuccCode;
import com.icbc.val.common.success.ISuccessCode;

import java.io.Serial;
import java.io.Serializable;

/**
 * 通用返回结果封装类
 *
 * @param <T>
 */
public class PlainResult<T> implements Serializable {
    @Serial
    private static final long serialVersionUID = -891639803790575917L;
    /**
     * 状态码
     */
    private String code;

    /**
     * 提示信息
     */
    private String msg;

    /**
     * 数据封装
     */
    private transient T result;

    public PlainResult() {
    }

    public PlainResult(String code, String msg, T result) {
        this.code = code;
        this.msg = msg;
        this.result = result;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public T getResult() {
        return result;
    }

    public void setResult(T result) {
        this.result = result;
    }

    public static PlainResult<Object> buildFailResult(BizException bizException, String appendDesc) {
        PlainResult<Object> plainResult = new PlainResult<>(bizException.getCode(), bizException.getDesc() + appendDesc, null);
        return plainResult;
    }

    @Deprecated
    public static PlainResult<Object> buildFailResult(String msg) {
        PlainResult<Object> plainResult = new PlainResult<>(CommonErrorCode.DEFAULT_ERROR_CODE, msg, null);
        return plainResult;
    }

    public static PlainResult<Object> buildFailResult(BizException bizException) {
        PlainResult<Object> plainResult = new PlainResult<>(bizException.getCode(), bizException.getDesc(), null);
        return plainResult;
    }

    /**
     * IErrorCode用于 RuntimeException处理
     *
     * @param errorCode
     * @return
     */
    public static PlainResult<Object> buildFailResult(IErrorCode errorCode) {
        PlainResult<Object> plainResult = new PlainResult<>(errorCode.getCode(), errorCode.getDesc(), null);
        return plainResult;
    }

    /**
     * IErrorCode用于 RuntimeException处理
     *
     * @param errorCode
     * @return
     */
    public static PlainResult<Object> buildFailResult(IErrorCode errorCode, String appendDesc) {
        PlainResult<Object> plainResult = new PlainResult<>(errorCode.getCode(), errorCode.getDesc() + appendDesc, null);
        return plainResult;
    }

    /**
     * 根据成功码 返回result为空的response
     *
     * @param successCode
     * @return
     */
    public static PlainResult<Object> buildSuccessResult(ISuccessCode successCode) {
        PlainResult<Object> plainResult = new PlainResult<>(successCode.getCode(), successCode.getDesc(), null);
        return plainResult;
    }

    /**
     * 根据成功码和result数据，返回response
     *
     * @param successCode
     * @return
     */
    public static <T> PlainResult<T> buildSuccessResult(ISuccessCode successCode, T result) {
        PlainResult<T> plainResult = new PlainResult<>(successCode.getCode(), successCode.getDesc(), result);
        return plainResult;
    }

    public static <T> PlainResult<T> buildSuccessResult(String msg) {
        return buildSuccessResult(msg, null);
    }

    public static <T> PlainResult<T> buildSuccessResult(String msg, T result) {
        PlainResult<T> plainResult = new PlainResult<>(CommonSuccCode.SUCCESS_CODE, msg, result);
        return plainResult;
    }
}
