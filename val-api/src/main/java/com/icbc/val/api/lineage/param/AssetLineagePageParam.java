package com.icbc.val.api.lineage.param;

import jakarta.validation.constraints.NotBlank;

/** 内网分页查询参数。 */
public class AssetLineagePageParam extends LineagePageParam {
    @NotBlank(message = "英文表名 tableEnName 必传")
    private String tableEnName = "";
    private String belongApp = "";
    private String dbSchema = "";
    private String nodeId = "";
    private String view = "mapped";
    public AssetLineagePageParam() { setFetchNum(50); }
    public String getTableEnName() { return tableEnName; }
    public void setTableEnName(String value) { this.tableEnName = value == null ? "" : value.strip(); }
    public String getBelongApp() { return belongApp; }
    public void setBelongApp(String value) { this.belongApp = value == null ? "" : value.strip(); }
    public String getDbSchema() { return dbSchema; }
    public void setDbSchema(String value) { this.dbSchema = value == null ? "" : value.strip(); }
    public String getNodeId() { return nodeId; }
    public void setNodeId(String value) { this.nodeId = value == null ? "" : value.strip(); }
    public String getView() { return view; }
    public void setView(String value) { this.view = value == null ? "" : value.strip(); }
}
