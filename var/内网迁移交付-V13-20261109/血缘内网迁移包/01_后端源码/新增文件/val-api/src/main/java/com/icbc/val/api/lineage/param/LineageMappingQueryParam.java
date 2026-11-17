package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageMappingQueryParam extends LineagePageParam {
    private String q = "";
    public LineageMappingQueryParam() { setFetchNum(100); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
}
