package com.icbc.val.domain.model.lineage.query;

import java.util.List;
import java.util.Set;

/** 批量邻接查询；表级关系通过字段所属表归并。 */
public record LineageNeighborQueryDO(
        List<String> ids,
        String level,
        String direction,
        boolean includeConstants,
        boolean includeSelf,
        int offset,
        int limit,
        boolean valueOnly) {
    public LineageNeighborQueryDO(
            List<String> ids,
            String level,
            String direction,
            boolean includeConstants,
            boolean includeSelf,
            int offset,
            int limit) {
        this(ids, level, direction, includeConstants, includeSelf, offset, limit, false);
    }

    public LineageNeighborQueryDO(
            List<String> ids,
            String level,
            String direction,
            boolean includeConstants,
            int offset,
            int limit) {
        this(ids, level, direction, includeConstants, false, offset, limit, false);
    }

    public LineageNeighborQueryDO {
        ids = LineageProjectionQueryDO.checkedIds(ids);
        if (ids.isEmpty()
                || level == null
                || !Set.of("table", "column").contains(level)
                || direction == null
                || !Set.of("upstream", "downstream", "both").contains(direction)
                || offset < 0
                || limit < 1
                || limit > 500
                || (valueOnly && !level.equals("column"))) {
            throw new IllegalArgumentException("邻接查询范围无效");
        }
    }
}
