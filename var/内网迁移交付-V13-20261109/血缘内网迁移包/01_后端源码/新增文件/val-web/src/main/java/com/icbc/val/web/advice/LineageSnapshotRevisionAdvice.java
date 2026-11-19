package com.icbc.val.web.advice;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** 在控制器完成写入、JSON 发出之前，补充已提交版本的响应头。 */
@RestControllerAdvice(basePackages = "com.icbc.val.web.controller.lineage")
public final class LineageSnapshotRevisionAdvice implements ResponseBodyAdvice<Object> {
    private final LineageService store;

    public LineageSnapshotRevisionAdvice(LineageService store) {
        this.store = store;
    }

    @Override
    public boolean supports(
            MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        // 查询响应头已经对应拦截器固定的快照；Servlet 消息转换器会追加响应头，
        // 重复设置会产生类似 "3,3" 的值，因此只在写响应中补充。
        if (HttpMethod.GET.equals(request.getMethod())
                || (request instanceof ServletServerHttpRequest servlet
                        && Boolean.TRUE.equals(
                                servlet.getServletRequest()
                                        .getAttribute(
                                                LineageSnapshotReadInterceptor.PINNED_READ)))) {
            return body;
        }
        var revision = store.snapshot().revision();
        response.getHeaders().set("X-Lineage-Revision", Long.toString(revision.revision()));
        response.getHeaders().set("X-Lineage-Epoch", revision.epoch());
        response.getHeaders().set("X-Lineage-Publication", revision.publicationId());
        return body;
    }
}
