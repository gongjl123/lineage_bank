package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageEvidenceQueryParam extends LineagePageParam {
    private String id = "";
    private String source = "";
    private String target = "";
    private String q = "";
    private String businessTag = "";
    private String businessRoot = "";
    private String view = "mapped";
    private String scopeMode = "proven";
    public LineageEvidenceQueryParam() { setFetchNum(30); }
    public String getId() { return id; }
    public void setId(String value) { this.id = value == null ? "" : value.strip(); }
    public String getSource() { return source; }
    public void setSource(String value) { this.source = value == null ? "" : value.strip(); }
    public String getTarget() { return target; }
    public void setTarget(String value) { this.target = value == null ? "" : value.strip(); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
    public String getBusinessTag() { return businessTag; }
    public void setBusinessTag(String value) { this.businessTag = value == null ? "" : value.strip(); }
    public String getBusinessRoot() { return businessRoot; }
    public void setBusinessRoot(String value) { this.businessRoot = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
    public String getScopeMode() { return scopeMode; }
    public void setScopeMode(String value) { this.scopeMode = value == null ? "" : value.strip(); }
}
