package com.icbc.val.domain.model.lineage.query;

import java.util.List;

public record LineageDocumentPageDO(long total, long allTotal, int offset, List<LineageProjectionRecordDO> items) {
    public LineageDocumentPageDO { items = List.copyOf(items); }
}
