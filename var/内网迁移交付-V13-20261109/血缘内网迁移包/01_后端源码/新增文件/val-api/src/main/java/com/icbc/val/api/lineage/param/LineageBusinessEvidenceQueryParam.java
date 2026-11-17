package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageBusinessEvidenceQueryParam extends LineagePageParam {
    private String id = "";
    private String view = "mapped";
    public LineageBusinessEvidenceQueryParam() { setFetchNum(20); }
    public String getId() { return id; }
    public void setId(String value) { this.id = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
