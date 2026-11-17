-- 在已安装查询投影 V3 的目标 schema 中执行；自定义表前缀时替换 lineage_。
-- 仅调整索引覆盖范围，不修改数据或投影版本。安排在没有导入任务时执行。
BEGIN;
DROP INDEX lineage_idx_query_records_source;
CREATE INDEX lineage_idx_query_records_source ON lineage_query_records(view_name,kind,source)
    WHERE source IS NOT NULL;
DROP INDEX lineage_idx_query_records_target;
CREATE INDEX lineage_idx_query_records_target ON lineage_query_records(view_name,kind,target)
    WHERE target IS NOT NULL;
DROP INDEX lineage_idx_query_records_source_parent;
CREATE INDEX lineage_idx_query_records_source_parent ON lineage_query_records(view_name,kind,source_parent)
    WHERE source_parent IS NOT NULL;
DROP INDEX lineage_idx_query_records_target_parent;
CREATE INDEX lineage_idx_query_records_target_parent ON lineage_query_records(view_name,kind,target_parent)
    WHERE target_parent IS NOT NULL;
DROP INDEX lineage_idx_query_records_issue;
CREATE INDEX lineage_idx_query_records_issue ON lineage_query_records(view_name,kind,code,ordinal)
    WHERE kind='ISSUE';
DROP INDEX lineage_idx_query_business_root;
CREATE INDEX lineage_idx_query_business_root ON lineage_query_records(view_name,kind,source,code,severity,target)
    WHERE kind='BUSINESS_LINK';
COMMIT;
