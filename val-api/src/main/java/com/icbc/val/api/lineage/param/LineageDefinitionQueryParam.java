package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageDefinitionQueryParam extends LineagePageParam {
    private String id = "";
    private String q = "";
    private String view = "mapped";
    public LineageDefinitionQueryParam() { setFetchNum(20); }
    public String getId() { return id; }
    public void setId(String value) { this.id = value == null ? "" : value.strip(); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
