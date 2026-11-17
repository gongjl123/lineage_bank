-- 仅用于停止全部实例后的 V4→V3 回退；先备份，再切换到保留的 V3 离线工具重建。
-- 本脚本清空查询明细并移除共享内容；原始 JSON、14 张基础表和 DQC 表不变。
-- 不能在执行后直接启动旧包：必须完成 V3 投影重建，不能手改格式号。
BEGIN;
DELETE FROM lineage_query_state;
TRUNCATE TABLE lineage_query_records;
ALTER TABLE lineage_query_records DROP COLUMN content_id;
DROP TABLE lineage_query_contents;
DROP INDEX lineage_idx_query_business_target;
CREATE INDEX lineage_idx_query_business_target ON lineage_query_records(view_name,kind,code,target);
COMMIT;
