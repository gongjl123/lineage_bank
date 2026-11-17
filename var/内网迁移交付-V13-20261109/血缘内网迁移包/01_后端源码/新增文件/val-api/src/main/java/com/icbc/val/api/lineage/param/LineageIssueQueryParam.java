package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageIssueQueryParam extends LineagePageParam {
    private String code = "";
    private String severity = "";
    private String q = "";
    private String view = "mapped";
    public LineageIssueQueryParam() { setFetchNum(50); }
    public String getCode() { return code; }
    public void setCode(String value) { this.code = value == null ? "" : value.strip(); }
    public String getSeverity() { return severity; }
    public void setSeverity(String value) { this.severity = value == null ? "" : value.strip(); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
