package com.icbc.val.common.exception;

import com.icbc.val.common.error.LineageErrorCode;
import java.util.Objects;

/** 血缘业务异常，复用公共 BizException，并保留导入、并发冲突等接口的 HTTP 状态。 */
public class LineageBizException extends BizException {
    private final LineageErrorCode errorCode;

    public LineageBizException(LineageErrorCode code) { this(code, code.getDesc()); }

    public LineageBizException(LineageErrorCode code, String desc) {
        super(Objects.requireNonNull(code), desc == null || desc.isBlank() ? code.getDesc() : desc);
        this.errorCode = code;
    }

    public int getStatus() { return errorCode.getStatus(); }
}
