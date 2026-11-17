-- 暂停全部实例和写入后执行，再启动旧版 V4 程序。
-- 必须先恢复大表中的排序；不能直接将格式标记改回 4。
BEGIN;
UPDATE lineage_query_records SET ordinal=(SELECT o.ordinal FROM lineage_query_record_order o WHERE o.id=lineage_query_records.id)
WHERE EXISTS (SELECT 1 FROM lineage_query_record_order o WHERE o.id=lineage_query_records.id AND o.ordinal<>lineage_query_records.ordinal);
UPDATE lineage_query_state SET format_version=4 WHERE format_version=5;
DROP TABLE lineage_query_record_order;
COMMIT;
