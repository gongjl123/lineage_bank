package com.icbc.val.domain.model.lineage.query;

import java.util.Set;

/** 业务查询共享所属读取会话的事务、数据版本和累计读取上限。 */
public record LineageBusinessQueryDO(
        String view, String root, String tag, Purpose purpose, String scopeMode, String direction) {
    public enum Purpose {
        FIELD,
        ANNOTATION,
        EVIDENCE,
        SEARCH
    }

    public LineageBusinessQueryDO(
            String view, String root, String tag, Purpose purpose, String scopeMode) {
        this(view, root, tag, purpose, scopeMode, "both");
    }

    public LineageBusinessQueryDO {
        root = root == null ? "" : root;
        if (view == null
                || !Set.of("raw", "mapped").contains(view)
                || purpose == null
                || tag == null
                || tag.isBlank()
                || !tag.equals(tag.strip())
                || root.length() > 4096
                || (purpose != Purpose.SEARCH && root.isEmpty())
                || scopeMode == null
                || !Set.of("proven", "legacy").contains(scopeMode)
                || direction == null
                || !Set.of("upstream", "downstream", "both").contains(direction)) {
            throw new IllegalArgumentException("业务血缘读取范围无效");
        }
    }
}
