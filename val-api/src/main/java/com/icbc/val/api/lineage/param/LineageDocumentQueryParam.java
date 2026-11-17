package com.icbc.val.api.lineage.param;

/** 内网分页查询参数。 */
public class LineageDocumentQueryParam extends LineagePageParam {
    private String line = "";
    private String application = "";
    private String q = "";
    public LineageDocumentQueryParam() { setFetchNum(50); }
    public String getLine() { return line; }
    public void setLine(String value) { this.line = value == null ? "" : value.strip(); }
    public String getApplication() { return application; }
    public void setApplication(String value) { this.application = value == null ? "" : value.strip(); }
    public String getQ() { return q; }
    public void setQ(String value) { this.q = value == null ? "" : value.strip(); }
}
