-- 在已安装 V3 及“查询明细索引精简.sql”的 schema 执行；按实际配置替换 lineage_。
-- 这是查询派生格式升级，基础 schema_version 仍为 12，原始 JSON 和 DQC 表不变。
-- 暂停写入后执行，随后用 V4 离线工具重新发布查询投影；完成前新实例拒绝按需查询。
-- 全部表结构就绪后，在同一目标 schema 执行“血缘表及字段中文注释.sql”补齐表/字段说明。
BEGIN;
CREATE TABLE lineage_query_contents (id VARCHAR(64) PRIMARY KEY, detail TEXT NOT NULL);
ALTER TABLE lineage_query_records ADD COLUMN content_id VARCHAR(64);
DROP INDEX lineage_idx_query_business_target;
CREATE INDEX lineage_idx_query_business_target ON lineage_query_records(view_name,kind,code,target)
    WHERE kind IN ('BUSINESS_SUMMARY','BUSINESS_NODE','BUSINESS_PLAN','BUSINESS_BRANCH','BUSINESS_DIAGNOSTIC');
DELETE FROM lineage_query_state;
COMMIT;
