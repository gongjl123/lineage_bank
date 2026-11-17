package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageTagQueryParam extends LineagePageParam {
    private String q = "";
    private String id = "";
    private String view = "mapped";
    public LineageTagQueryParam() { setFetchNum(50); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
    public String getId() { return id; }
    public void setId(String value) { this.id = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
