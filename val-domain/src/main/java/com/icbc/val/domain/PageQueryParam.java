package com.icbc.val.domain;

/**
     * 内网通用分页参数，由具体查询入口设置默认值并校验范围。
 */
public class PageQueryParam {
    /**
     * 从 1 开始的页码，不是数据库行偏移。
     */
    private int begNum;

    /**
     * 每页数量，具体上限由业务查询约定。
     */
    private int fetchNum;

    public int getBegNum() {
        return begNum;
    }

    public void setBegNum(int begNum) {
        this.begNum = begNum;
    }

    public int getFetchNum() {
        return fetchNum;
    }

    public void setFetchNum(int fetchNum) {
        this.fetchNum = fetchNum;
    }
}
