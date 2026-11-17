package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageNodeQueryParam extends LineagePageParam {
    private String q = "";
    private String kind = "table";
    private String namespace = "";
    private String status = "all";
    private String parentId = "";
    private String businessTag = "";
    private String line = "";
    private String view = "mapped";
    public LineageNodeQueryParam() { setFetchNum(50); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
    public String getKind() { return kind; }
    public void setKind(String value) { this.kind = value == null ? "" : value.strip(); }
    public String getNamespace() { return namespace; }
    public void setNamespace(String value) { this.namespace = value == null ? "" : value.strip(); }
    public String getStatus() { return status; }
    public void setStatus(String value) { this.status = value == null ? "" : value.strip(); }
    public String getParentId() { return parentId; }
    public void setParentId(String value) { this.parentId = value == null ? "" : value.strip(); }
    public String getBusinessTag() { return businessTag; }
    public void setBusinessTag(String value) { this.businessTag = value == null ? "" : value.strip(); }
    public String getLine() { return line; }
    public void setLine(String value) { this.line = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
