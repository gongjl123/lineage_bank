package com.icbc.val.domain.model.lineage.query;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 已发布查询记录的范围。用户不能提供物理表名、排序表达式或 SQL。 */
public record LineageRecordQueryDO(
        Kind kind,
        String view,
        String root,
        String source,
        String target,
        String text,
        String code,
        String severity,
        int offset,
        int limit) {
    public enum Kind {
        EVIDENCE,
        DEFINITION,
        ISSUE,
        MAPPING_STATUS,
        STATS,
        LINES,
        MAPPING_SUMMARY,
        BUSINESS_SUMMARY,
        BUSINESS_NODE,
        BUSINESS_BRANCH,
        BUSINESS_DIAGNOSTIC,
        BUSINESS_PLAN,
        BUSINESS_LINK
    }

    public LineageRecordQueryDO {
        if (kind == null || view == null || !Set.of("raw", "mapped").contains(view)) {
            throw new IllegalArgumentException("查询记录类型或视图无效");
        }
        root = clean(root);
        source = clean(source);
        target = clean(target);
        text = clean(text);
        code = clean(code);
        severity = clean(severity);
        for (String id : List.of(root, source, target)) {
            if (id.length() > 4096) {
                throw new IllegalArgumentException("节点 ID 过长");
            }
        }
        int max =
                switch (kind) {
                    case EVIDENCE, DEFINITION, BUSINESS_BRANCH, BUSINESS_DIAGNOSTIC -> 100;
                    case MAPPING_STATUS -> 500;
                    default -> 200;
                };
        if (offset < 0 || limit < 1 || limit > max || text.length() > 200) {
            throw new IllegalArgumentException("查询记录范围无效，请缩小查询条件");
        }
        boolean scoped =
                Set.of(
                                Kind.EVIDENCE,
                                Kind.DEFINITION,
                                Kind.BUSINESS_NODE,
                                Kind.BUSINESS_BRANCH,
                                Kind.BUSINESS_DIAGNOSTIC,
                                Kind.BUSINESS_PLAN)
                        .contains(kind);
        if ((scoped && root.isEmpty())
                || (!scoped && kind != Kind.BUSINESS_SUMMARY && !root.isEmpty())
                || (kind != Kind.EVIDENCE && (!source.isEmpty() || !target.isEmpty()))
                || (kind != Kind.ISSUE && !kind.name().startsWith("BUSINESS_") && !code.isEmpty())
                || (kind != Kind.ISSUE && !severity.isEmpty())) {
            throw new IllegalArgumentException("查询范围与记录类型不匹配");
        }
        if (Set.of(Kind.STATS, Kind.LINES, Kind.MAPPING_SUMMARY).contains(kind)
                && (offset != 0 || limit != 1 || !text.isEmpty())) {
            throw new IllegalArgumentException("汇总记录必须单项读取");
        }
        if (Set.of(Kind.MAPPING_STATUS, Kind.MAPPING_SUMMARY).contains(kind)
                && !view.equals("mapped")) {
            throw new IllegalArgumentException("映射状态仅支持映射视图");
        }
    }

    public String pattern() {
        String value =
                kind == Kind.EVIDENCE || kind == Kind.DEFINITION || kind == Kind.BUSINESS_SUMMARY
                        ? text.toLowerCase(Locale.ROOT)
                        : text.toUpperCase(Locale.ROOT);
        return "%" + value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }
}
