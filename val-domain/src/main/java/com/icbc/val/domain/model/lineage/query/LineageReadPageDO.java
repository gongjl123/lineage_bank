package com.icbc.val.domain.model.lineage.query;

import java.util.List;

/** 仓储内部页，应用层转换为宿主 PlainPage。 */
public record LineageReadPageDO<T>(long total, int offset, List<T> items) {
    public LineageReadPageDO {
        items = List.copyOf(items);
    }
}
