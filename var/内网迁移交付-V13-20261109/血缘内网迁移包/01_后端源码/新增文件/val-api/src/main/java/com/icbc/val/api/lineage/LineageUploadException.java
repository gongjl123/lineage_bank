package com.icbc.val.api.lineage;

import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;
public class LineageUploadException extends LineageBizException {

    public LineageUploadException(String message) {
        this(message, Status.UNPROCESSABLE_ENTITY);
    }

    public LineageUploadException(String message, Status status) {
        super(switch (status) {
            case NOT_FOUND -> LineageErrorCode.NOT_FOUND;
            case CONFLICT -> LineageErrorCode.STATE_CONFLICT;
            case UNPROCESSABLE_ENTITY -> LineageErrorCode.INVALID_DATA;
            case PAYLOAD_TOO_LARGE -> LineageErrorCode.PAYLOAD_TOO_LARGE;
            case INTERNAL_SERVER_ERROR -> LineageErrorCode.INTERNAL_ERROR;
        }, message);
    }

    public int status() {
        return getStatus();
    }

    public enum Status {
        NOT_FOUND, CONFLICT, UNPROCESSABLE_ENTITY, PAYLOAD_TOO_LARGE, INTERNAL_SERVER_ERROR
    }
}
