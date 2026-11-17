package com.icbc.val.web.response;

import com.icbc.val.common.PlainResult;
import java.util.Map;

/** 保留血缘错误的校验明细和冲突信息，直接使用公共 PlainResult。 */
public final class LineageErrorResponses {
    private LineageErrorResponses() { }

    public static PlainResult<Map<String, Object>> failure(Map<String, Object> details, int status) {
        Object code = details.getOrDefault("code", Integer.toString(status));
        Object detail = details.get("detail");
        return new PlainResult<>(String.valueOf(code), detail == null ? "请求处理失败" : String.valueOf(detail), details);
    }
}
