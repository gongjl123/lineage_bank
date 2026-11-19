package com.icbc.val.domain.model.lineage.query;

import java.util.Locale;

/** 导入同名候选和历史路径别名；只按明确归属/名称/ID 查询。 */
public record LineageDocumentMatchDO(
        Kind kind, String scope, String filename, String scriptName, String nativeId) {
    public enum Kind {
        NAME,
        LEGACY
    }

    public LineageDocumentMatchDO {
        if (kind == null
                || scope == null
                || scope.isBlank()
                || scope.length() > 200
                || filename == null
                || filename.isBlank()
                || filename.length() > 4096
                || scriptName == null
                || scriptName.length() > 4096
                || nativeId == null
                || nativeId.length() > 4096) {
            throw new IllegalArgumentException("文档候选查询条件无效");
        }
        filename = basename(filename);
        scriptName = basename(scriptName);
    }

    public String scopeLower() {
        return scope.toLowerCase(Locale.ROOT);
    }

    public String filenamePattern() {
        return "%/" + escaped(filename);
    }

    public String scriptPattern() {
        return "%/" + escaped(scriptName);
    }

    private static String escaped(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String basename(String value) {
        String path = value.replace('\\', '/');
        return path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }
}
