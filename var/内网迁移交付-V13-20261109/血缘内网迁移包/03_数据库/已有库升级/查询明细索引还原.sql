-- 需要撤销“查询明细索引精简.sql”时，在同一 schema、无导入任务时执行。
-- 自定义表前缀时替换 lineage_；不修改数据或投影版本。
BEGIN;
DROP INDEX lineage_idx_query_records_source;
CREATE INDEX lineage_idx_query_records_source ON lineage_query_records(view_name,kind,source);
DROP INDEX lineage_idx_query_records_target;
CREATE INDEX lineage_idx_query_records_target ON lineage_query_records(view_name,kind,target);
DROP INDEX lineage_idx_query_records_source_parent;
CREATE INDEX lineage_idx_query_records_source_parent ON lineage_query_records(view_name,kind,source_parent);
DROP INDEX lineage_idx_query_records_target_parent;
CREATE INDEX lineage_idx_query_records_target_parent ON lineage_query_records(view_name,kind,target_parent);
DROP INDEX lineage_idx_query_records_issue;
CREATE INDEX lineage_idx_query_records_issue ON lineage_query_records(view_name,kind,code,ordinal);
DROP INDEX lineage_idx_query_business_root;
CREATE INDEX lineage_idx_query_business_root ON lineage_query_records(view_name,kind,source,code,severity,target);
COMMIT;
