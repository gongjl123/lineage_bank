package com.icbc.val.common;

import java.io.Serializable;
import java.util.List;

/**
 * 内网通用分页响应，分别记录当前页数据、总记录数、页码和页大小。
 *
 * @param <T> 单条分页记录的类型
 */
public class PlainPage<T> implements Serializable {
    private static final long serialVersionUID = -3958876548845170382L;

    /**
     * 结果集
     */
    private transient List<T> list;

    /**
     * 总记录数
     */
    private long totalNum;

    /**
     * 当前页码
     */
    private int pageNum;

    /**
     * 每页的数量
     */
    private              int      pageSize;

    /**
     * 当前页的数量, 最后一页数量和pageSize可能不同
     */
    private              int      size;

    /**
     * 总页数
     */
    private int pages;

    public PlainPage() {
    }

    public PlainPage(List<T> list) {
        this.list = list;
        // 参考pagehelper  new PageInfo
        this.totalNum = list.size();
        this.pageNum = 1;
        this.pageSize = list.size();
        this.pages = this.pageSize > 0 ? 1 : 0;
    }

    public PlainPage(PlainPage source, List<T> list) {
        this.list = list;
        this.totalNum = source.totalNum;
        this.pageNum = source.pageNum;
        this.pageSize = source.pageSize;
        this.size = source.size;
        this.pages = source.pages;
    }

    public PlainPage(List<T> list, long totalNum) {
        this.list = list;
        this.totalNum = totalNum;
    }


    public static <T> PlainPage<T> of(List<T> list) {
        return new PlainPage<T>(list);
    }

    public List<T> getList() {
        return list;
    }

    public void setList(List<T> list) {
        this.list = list;
    }

    public long getTotalNum() {
        return totalNum;
    }

    public void setTotalNum(long totalNum) {
        this.totalNum = totalNum;
    }

    public int getPageNum() {
        return pageNum;
    }

    public void setPageNum(int pageNum) {
        this.pageNum = pageNum;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public int getSize() {
        return size;
    }

    public void setSize(int size) {
        this.size = size;
    }

    public int getPages() {
        return pages;
    }

    public void setPages(int pages) {
        this.pages = pages;
    }
}
