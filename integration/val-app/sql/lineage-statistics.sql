-- 首次完整导入或大批量变更后，在实际目标 schema 的同一连接执行。
-- 例如先 SET search_path TO fsisval; 自定义表前缀时对应替换 lineage_。
-- 只更新优化器统计信息，不清空业务数据，不改变血缘发布版本。
ANALYZE lineage_entities;
ANALYZE lineage_query_nodes;
ANALYZE lineage_query_edges;
ANALYZE lineage_query_aliases;
ANALYZE lineage_query_records;
ANALYZE lineage_query_contents;
ANALYZE lineage_query_record_order;
