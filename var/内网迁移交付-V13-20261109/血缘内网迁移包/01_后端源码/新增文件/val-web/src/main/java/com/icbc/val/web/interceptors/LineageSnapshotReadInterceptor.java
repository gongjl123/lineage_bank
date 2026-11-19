package com.icbc.val.web.interceptors;

import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.web.response.LineageErrorResponses;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import java.io.IOException;
import java.util.Map;
import java.util.Set;

/** 登录校验通过后，为血缘只读请求固定发布快照，请求结束时释放。 */
@Component
public final class LineageSnapshotReadInterceptor implements HandlerInterceptor {
    public static final String PINNED_READ =
            LineageSnapshotReadInterceptor.class.getName() + ".pinnedRead";
    private static final Set<String> POST_QUERIES =
            Set.of(
                    "/lineage-service/nodes",
                    "/lineage-service/issues",
                    "/lineage-service/document-files",
                    "/lineage-service/table-mappings",
                    "/lineage-service/mapping-status",
                    "/lineage-service/business-tags",
                    "/lineage-service/business-branches",
                    "/lineage-service/business-label-evidence",
                    "/lineage-service/evidence",
                    "/lineage-service/definitions",
                    "/lineage-service/asset-lineage/resolve",
                    "/lineage-service/asset-lineage/summary",
                    "/lineage-service/asset-lineage/business-tags",
                    "/lineage-service/document-files/reassign/preview");
    private final LineageService store;
    private final ObjectMapper json;

    public LineageSnapshotReadInterceptor(LineageService store, ObjectMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // 内网分页使用 POST，因此读取性质由路由约定判断，不能只看 HTTP 方法。
        boolean read =
                "GET".equals(request.getMethod())
                        || ("POST".equals(request.getMethod()) && POST_QUERIES.contains(path));
        if (!read) {
            return true;
        }
        DatabaseRevision revision = store.pinSnapshot().revision();
        request.setAttribute(PINNED_READ, Boolean.TRUE);
        boolean accepted = false;
        try {
            headers(response, revision);
            // 实例落后于调用方已见版本时返回可重试状态，不返回旧数据伪装成功。
            if (!satisfies(request, revision)) {
                response.setStatus(409);
                response.setContentType("application/json;charset=UTF-8");
                response.setHeader("Retry-After", "2");
                Map<String, Object> body =
                        Map.of(
                                "code",
                                "SNAPSHOT_REFRESHING",
                                "detail",
                                "当前实例正在同步查询数据，请稍后重试。",
                                "loaded_revision",
                                revision);
                json.writeValue(
                        response.getOutputStream(), LineageErrorResponses.failure(body, 409));
                return false;
            }
            accepted = true;
            return true;
        } finally {
            // preHandle 返回 false 或抛异常时，MVC 不会调用本拦截器的 afterCompletion。
            if (!accepted) {
                release(request);
            }
        }
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception failure) {
        release(request);
    }

    private void release(HttpServletRequest request) {
        if (Boolean.TRUE.equals(request.getAttribute(PINNED_READ))) {
            store.unpinSnapshot();
            request.removeAttribute(PINNED_READ);
        }
    }

    /** epoch 变化表示数据库版本序列改变；同一 epoch 内只接受达到最低 revision 的读取。 */
    private boolean satisfies(HttpServletRequest request, DatabaseRevision revision) {
        String minimum = request.getHeader("X-Lineage-Min-Revision");
        String epoch = request.getHeader("X-Lineage-Epoch");
        if (epoch != null && !epoch.equals(revision.epoch())) {
            return false;
        }
        if (minimum == null || minimum.isBlank()) {
            return true;
        }
        try {
            long required = Long.parseLong(minimum);
            return required >= 0 && revision.revision() >= required;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private void headers(HttpServletResponse response, DatabaseRevision revision) {
        response.setHeader("X-Lineage-Revision", Long.toString(revision.revision()));
        response.setHeader("X-Lineage-Epoch", revision.epoch());
        response.setHeader("X-Lineage-Publication", revision.publicationId());
    }
}
