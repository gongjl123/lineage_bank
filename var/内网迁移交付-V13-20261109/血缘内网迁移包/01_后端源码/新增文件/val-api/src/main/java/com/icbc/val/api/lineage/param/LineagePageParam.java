package com.icbc.val.api.lineage.param;

import com.icbc.val.domain.PageQueryParam;

/** 内网页码入参：begNum 从 1 开始，fetchNum 为页大小；图引擎内部使用从零开始的偏移。 */
public class LineagePageParam extends PageQueryParam {
    public LineagePageParam() {
        setBegNum(1);
        setFetchNum(50);
    }

    /** 校验页码和单页上限，再计算偏移；使用 long 中间值防止乘法溢出。 */
    public int offset() {
        if (getBegNum() < 1 || getFetchNum() < 1 || getFetchNum() > 500) {
            throw new IllegalArgumentException("begNum 必须大于等于 1，fetchNum 必须在 1 到 500 之间");
        }
        long offset = (long) (getBegNum() - 1) * getFetchNum();
        if (offset > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("请求页码超出支持范围");
        }
        return (int) offset;
    }
}
