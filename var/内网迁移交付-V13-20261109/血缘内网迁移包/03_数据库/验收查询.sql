-- 在实际目标schema的同一连接执行，例如先 SET search_path TO fsisval;
-- 本文件只查询，不写入或清理任何数据，不统计DQC表数量。
SELECT current_schema() AS target_schema;
SELECT version,created_at FROM lineage_schema_version;
SELECT format_version,epoch,revision,document_revision,catalog_version,publication_id FROM lineage_query_state;
SELECT d.epoch=q.epoch AND d.revision=q.revision
    AND d.document_revision=q.document_revision AND d.catalog_version=q.catalog_version
    AND d.publication_id=q.publication_id AS publication_matches
FROM lineage_data_state d JOIN lineage_query_state q ON q.id=d.id;

-- 当前 V14/V5 完整版本应为22张血缘表，带注释的字段数应为119；DQC两表不计入。
SELECT count(*) AS lineage_tables,
    sum(CASE WHEN obj_description(c.oid,'pg_class') IS NOT NULL THEN 1 ELSE 0 END) AS commented_tables
FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname=current_schema() AND c.relkind='r' AND left(c.relname,8)='lineage_';
SELECT count(*) AS lineage_columns,
    sum(CASE WHEN col_description(c.oid,a.attnum) IS NOT NULL THEN 1 ELSE 0 END) AS commented_columns
FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace JOIN pg_attribute a ON a.attrelid=c.oid
WHERE n.nspname=current_schema() AND c.relkind='r' AND left(c.relname,8)='lineage_'
    AND a.attnum>0 AND NOT a.attisdropped;
SELECT tablename,indexname,indexdef FROM pg_indexes
WHERE schemaname=current_schema() AND left(tablename,8)='lineage_' ORDER BY tablename,indexname;
SELECT count(*) AS documents FROM lineage_documents;
-- 两项应相等，缺失/多余排序应为0。
SELECT (SELECT count(*) FROM lineage_query_records) AS query_records,
       (SELECT count(*) FROM lineage_query_record_order) AS query_orders;
SELECT count(*) AS missing_or_extra_orders FROM lineage_query_records r
FULL JOIN lineage_query_record_order o ON o.id=r.id WHERE r.id IS NULL OR o.id IS NULL;
SELECT kind,count(*) AS active_records FROM lineage_shared_records WHERE active<>0 GROUP BY kind;
-- 成功导入、取消或过期后应清理对应暂存内容；失败待重试或校验待确认时保留。
SELECT count(*) AS staged_files,COALESCE(sum(octet_length(content)),0) AS staged_bytes FROM lineage_upload_contents;
