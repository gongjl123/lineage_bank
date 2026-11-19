package com.icbc.val.domain.model.lineage.query;

import java.util.List;
import java.util.Objects;

/** 原始投影查询条件；SQL 表名和表达式不由调用方提供。 */
public record LineageProjectionQueryDO(
        Kind kind,
        List<String> ids,
        String parentId,
        List<String> sources,
        List<String> targets,
        int offset,
        int limit) {
    public enum Kind {
        NODE,
        DEFINITION,
        RELATION
    }

    public LineageProjectionQueryDO {
        Objects.requireNonNull(kind, "查询类型不能为空");
        ids = checkedIds(ids);
        sources = checkedIds(sources);
        targets = checkedIds(targets);
        parentId = parentId == null ? "" : parentId;
        if (offset < 0 || limit < 1 || limit > 500) {
            throw new IllegalArgumentException("投影分页范围无效");
        }
        if ((kind == Kind.NODE && (!sources.isEmpty() || !targets.isEmpty()))
                || (kind != Kind.NODE && !parentId.isEmpty())
                || (kind == Kind.DEFINITION && !sources.isEmpty())) {
            throw new IllegalArgumentException("查询条件与投影类型不匹配");
        }
        if (kind != Kind.NODE && ids.isEmpty() && sources.isEmpty() && targets.isEmpty()) {
            throw new IllegalArgumentException("加工定义和关系必须指定查询范围");
        }
    }

    static List<String> checkedIds(List<String> values) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > 200
                || values.stream()
                        .anyMatch(
                                value ->
                                        value == null
                                                || value.isBlank()
                                                || value.length() > 4096)) {
            throw new IllegalArgumentException("单批节点 ID 必须非空且不超过 200 个");
        }
        return values.stream().distinct().toList();
    }
}
