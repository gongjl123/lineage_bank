-- 根据实际部署的 schema 和表前缀分别执行。DQC 与血缘表可以位于不同 schema。
-- DBA 在维护窗口核对已有等价索引后按需创建，业务服务只读取 DQC。
CREATE INDEX IF NOT EXISTS lineage_dqc_table_en_lookup ON dqc_obj_table (upper(trim(table_en_name)));
CREATE INDEX IF NOT EXISTS lineage_dqc_column_en_lookup ON dqc_obj_column (table_id, upper(trim(column_en_name)));
CREATE INDEX IF NOT EXISTS lineage_mapping_target_lookup ON lineage_fsis_table_mappings (target_table);
