package com.icbc.val.app.api.impl.lineage.converter;

import com.icbc.val.common.PlainPage;
import java.util.List;

/** 填齐宿主分页元数据；空页也保留真实总数和请求的页大小。 */
public final class LineagePages {
    private LineagePages() {}

    public static void validate(int offset, int limit, int maximum) {
        if (offset < 0 || limit < 1 || limit > maximum) {
            throw new IllegalArgumentException(
                    "非法分页参数：offset 不能为负数，每页数量必须在 1 到 " + maximum + " 之间");
        }
    }

    public static <T> PlainPage<T> of(Long total, Long offset, int pageSize, List<T> list) {
        long count = total == null ? 0 : total;
        long start = offset == null ? 0 : offset;
        if (count < 0 || start < 0 || pageSize < 1) {
            throw new IllegalArgumentException("非法分页元数据");
        }
        PlainPage<T> page = new PlainPage<>();
        page.setList(list == null ? List.of() : list);
        page.setTotalNum(count);
        page.setPageNum(Math.toIntExact(start / pageSize + 1));
        page.setPageSize(pageSize);
        page.setSize(page.getList().size());
        page.setPages(Math.toIntExact(count / pageSize + (count % pageSize == 0 ? 0 : 1)));
        return page;
    }
}
