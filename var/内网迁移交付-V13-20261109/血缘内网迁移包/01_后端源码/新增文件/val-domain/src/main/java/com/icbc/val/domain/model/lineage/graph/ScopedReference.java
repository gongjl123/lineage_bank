package com.icbc.val.domain.model.lineage.graph;

/** 内部身份使用的归属前缀，不写入 SQL 文本或保留的原始 JSON 正文。 */
public final class ScopedReference {
    private ScopedReference() {}

    public static String encode(String application, String reference) {
        if (application == null || application.isEmpty()) {
            return reference;
        }
        return "@"
                + application.replace("%", "%25").replace("@", "%40").replace(":", "%3A")
                + "@"
                + reference;
    }

    public static String application(String reference) {
        if (reference == null || !reference.startsWith("@")) {
            return "";
        }
        int end = reference.indexOf('@', 1);
        if (end <= 1) {
            throw new IllegalArgumentException("Invalid scoped reference");
        }
        return reference
                .substring(1, end)
                .replace("%3A", ":")
                .replace("%40", "@")
                .replace("%25", "%");
    }

    public static String plain(String reference) {
        if (reference == null || !reference.startsWith("@")) {
            return reference;
        }
        application(reference);
        return reference.substring(reference.indexOf('@', 1) + 1);
    }

    public static String inScopeOf(String source, String reference) {
        return encode(application(source), reference);
    }
}
