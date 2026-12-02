package com.icbc.val.web.exception;

import com.icbc.val.domain.model.lineage.exception.LineageReadVersionException;
import com.icbc.val.domain.model.lineage.exception.LineageReadLimitException;

import com.icbc.val.api.lineage.LineageImportJobNotFoundException;
import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.PlainResult;
import com.icbc.val.web.response.LineageErrorResponses;
import com.icbc.val.common.exception.LineageBizException;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.common.exception.LineageDataValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 仅处理血缘控制器异常，避免接管宿主其他接口。
 * 普通业务失败沿用 HTTP 200 加业务错误码；版本等待、参数绑定和服务不可用保留对应 HTTP 状态。
 */
@RestControllerAdvice(basePackages = "com.icbc.val.web.controller.lineage")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LineageExceptionHandler {
    private static final String DETAIL_FIELD = "detail";

    private static final Logger LOGGER = LoggerFactory.getLogger(LineageExceptionHandler.class);
    @ExceptionHandler(com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException.class)
    public ResponseEntity<PlainResult<?>> publicationLimit(com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException exception) {
        return ResponseEntity.status(422).body(result(422,"code","LINEAGE_PUBLICATION_LIMIT",DETAIL_FIELD,exception.getMessage()));
    }

    @ExceptionHandler(com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException.class)
    public ResponseEntity<PlainResult<?>> readProjection(com.icbc.val.domain.model.lineage.exception.LineageReadProjectionException exception) {
        return ResponseEntity.status(503).body(result(503, "code", "LINEAGE_PROJECTION_NOT_READY", DETAIL_FIELD, exception.getMessage()));
    }

    @ExceptionHandler(LineageReadVersionException.class)
    public ResponseEntity<PlainResult<?>> readVersion(LineageReadVersionException exception) {
        return ResponseEntity.status(409).header("Retry-After", "2")
                .body(result(409, "code", "SNAPSHOT_REFRESHING", DETAIL_FIELD, exception.getMessage()));
    }

    @ExceptionHandler(LineageReadLimitException.class)
    public ResponseEntity<PlainResult<?>> readLimit(LineageReadLimitException exception) {
        return ResponseEntity.status(422)
                .body(result(422, "code", "LINEAGE_READ_LIMIT", DETAIL_FIELD, exception.getMessage()));
    }

    @ExceptionHandler(LineageDataValidationException.class)
    public ResponseEntity<PlainResult<?>> validation(LineageDataValidationException exception) {
        return ResponseEntity.ok().body(result(422, "code", exception.getCode(), DETAIL_FIELD, exception.getMessage(),
                "issues", exception.getIssues()));
    }

    @ExceptionHandler(LineageImportJobNotFoundException.class)
    public ResponseEntity<PlainResult<?>> jobNotFound(LineageImportJobNotFoundException exception) {
        return ResponseEntity.ok().body(result(404, "code", LineageErrorCode.NOT_FOUND.getCode(), DETAIL_FIELD, exception.getMessage()));
    }

    @ExceptionHandler(LineageUploadException.class)
    public ResponseEntity<PlainResult<?>> upload(LineageUploadException exception) {
        return business(exception);
    }

    @ExceptionHandler(LineageBizException.class)
    public ResponseEntity<PlainResult<?>> business(LineageBizException exception) {
        if (exception.getStatus() >= 500) {
            LOGGER.error("Lineage business operation failed code={}", exception.getCode(), exception);
        }
        int httpStatus = switch (exception.getStatus()) { case 400, 404, 409, 422 -> 200; default -> exception.getStatus(); };
        return ResponseEntity.status(httpStatus).body(result(exception.getStatus(), "code", exception.getCode(), DETAIL_FIELD,
                exception.getStatus() >= 500 ? LineageErrorCode.INTERNAL_ERROR.getDesc() : exception.getDesc()));
    }

    @ExceptionHandler(com.icbc.val.common.exception.BizException.class)
    public PlainResult<Object> hostBusiness(com.icbc.val.common.exception.BizException exception) {
        return PlainResult.buildFailResult(exception);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<PlainResult<?>> conflict(IllegalStateException exception) {
        return ResponseEntity.ok().body(result(409, "code", LineageErrorCode.STATE_CONFLICT.getCode(), DETAIL_FIELD, exception.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<PlainResult<?>> invalid(Exception exception) {
        String message = exception instanceof MethodArgumentNotValidException invalid
                ? invalid.getBindingResult().getAllErrors().stream()
                    .map(error -> String.valueOf(error.getDefaultMessage())).collect(java.util.stream.Collectors.joining("; "))
                : exception.getMessage();
        return ResponseEntity.ok().body(result(422, "code", LineageErrorCode.INVALID_DATA.getCode(), DETAIL_FIELD, message));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, ServletRequestBindingException.class, TypeMismatchException.class})
    public ResponseEntity<PlainResult<?>> request() {
        return ResponseEntity.badRequest().body(result(400, "code", LineageErrorCode.INVALID_REQUEST.getCode(),
                DETAIL_FIELD, LineageErrorCode.INVALID_REQUEST.getDesc()));
    }

    @ExceptionHandler(LineageStorageException.class)
    public ResponseEntity<PlainResult<?>> storage(LineageStorageException exception) {
        LOGGER.error("Lineage database operation failed", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(result(503, "code", LineageErrorCode.STORAGE_UNAVAILABLE.getCode(),
                        DETAIL_FIELD, LineageErrorCode.STORAGE_UNAVAILABLE.getDesc()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<PlainResult<?>> unexpected(Exception exception) {
        // 保留框架给出的 405/406/415/413 等状态码，避免统一误报为服务器内部异常。
        if (exception instanceof ErrorResponse error && error.getStatusCode().value() < 500) {
            int status = error.getStatusCode().value();
            return ResponseEntity.status(status).headers(error.getHeaders())
                    .body(result(status, "code", Integer.toString(status), DETAIL_FIELD, "请求方法、类型或大小不符合接口要求"));
        }
        LOGGER.error("Unexpected lineage operation failure", exception);
        return ResponseEntity.internalServerError().body(result(500, "code", LineageErrorCode.INTERNAL_ERROR.getCode(),
                DETAIL_FIELD, LineageErrorCode.INTERNAL_ERROR.getDesc()));
    }

    private PlainResult<?> result(int status, Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            result.put(String.valueOf(values[index]), values[index + 1]);
        }
        return LineageErrorResponses.failure(result, status);
    }
}
