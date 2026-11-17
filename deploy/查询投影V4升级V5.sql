-- 暂停全部旧版实例和写入任务后，在原目标 schema 执行；按实际配置替换 lineage_。
-- 基础结构仍为 14。查询格式 V5 将分页位置独立存储，原始 JSON 和 DQC 表不变。
-- 现有 V4 查询结果直接补齐排序；新代码首次发布时转换稳定 ID，之后受益于增量写入。
-- 完成后执行本包“血缘表及字段中文注释.sql”，补齐新表说明；统计维护单独在事务外执行。
BEGIN;
CREATE TABLE lineage_query_record_order (id VARCHAR(255) PRIMARY KEY, ordinal BIGINT NOT NULL);
INSERT INTO lineage_query_record_order(id,ordinal) SELECT id,ordinal FROM lineage_query_records;
UPDATE lineage_query_state SET format_version=5 WHERE format_version=4;
COMMIT;
