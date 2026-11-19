package com.icbc.val.domain.model.lineage;

import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;

public record LineageIssue(
        String code,
        String message,
        String document,
        String location,
        Severity severity,
        Map<String, Object> data)
        implements java.io.Serializable {

    public LineageIssue {
        data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }

    public enum Severity {
        INFO,
        WARNING,
        ERROR
    }

    public static LineageIssue of(
            String code, String message, String document, String location, Severity severity) {
        return new LineageIssue(code, message, document, location, severity, Map.of());
    }

    public LineageIssue with(String key, Object value) {
        java.util.LinkedHashMap<String, Object> values = new java.util.LinkedHashMap<>(data);
        values.put(key, value);
        return new LineageIssue(code, message, document, location, severity, values);
    }

    public Map<String, Object> displayRecord() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", code);
        row.put("message", message);
        row.put("document", document);
        row.put("location", location);
        row.put("severity", severity.name().toLowerCase(java.util.Locale.ROOT));
        row.put("data", data);
        return row;
    }
}
