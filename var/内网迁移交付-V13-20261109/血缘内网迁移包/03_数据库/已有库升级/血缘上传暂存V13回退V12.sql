-- 停止所有血缘实例，完成或取消 V13 上传、校验和导入任务后执行。
-- 只撤销本轮上传内容暂存表；正式数据、查询 V4、DQC 数据保持。
-- 执行成功后配套恢复 V12 运行包及旧版所需的文件目录配置。
BEGIN;
DO $$
BEGIN
    IF (SELECT count(*) FROM lineage_schema_version) <> 1
       OR NOT EXISTS (SELECT 1 FROM lineage_schema_version WHERE version=13) THEN
        RAISE EXCEPTION 'Expected lineage schema version 13';
    END IF;
    IF EXISTS (SELECT 1 FROM lineage_shared_records WHERE active=1 AND kind IN ('uploads','jobs'))
       OR EXISTS (SELECT 1 FROM lineage_upload_contents) THEN
        RAISE EXCEPTION 'Finish or cancel staged upload/import tasks before rollback';
    END IF;
END $$;
DROP TABLE lineage_upload_contents;
UPDATE lineage_schema_version SET version=12 WHERE version=13;
COMMENT ON COLUMN lineage_schema_version.version IS '已安装的基础表结构版本号；当前为12，与查询派生格式版本独立';
COMMIT;
