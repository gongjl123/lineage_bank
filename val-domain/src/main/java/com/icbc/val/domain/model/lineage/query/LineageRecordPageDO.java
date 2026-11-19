package com.icbc.val.domain.model.lineage.query;

import java.util.List;

public record LineageRecordPageDO(
        long total,
        long unfilteredTotal,
        long directUpstream,
        long directDownstream,
        long internal,
        int offset,
        List<LineageProjectionRecordDO> items,
        java.util.Map<String, Long> statusCounts) {
    public LineageRecordPageDO(
            long total,
            long unfilteredTotal,
            long directUpstream,
            long directDownstream,
            long internal,
            int offset,
            List<LineageProjectionRecordDO> items) {
        this(
                total,
                unfilteredTotal,
                directUpstream,
                directDownstream,
                internal,
                offset,
                items,
                java.util.Map.of());
    }

    public LineageRecordPageDO {
        items = List.copyOf(items);
        statusCounts = java.util.Map.copyOf(statusCounts);
    }
}
