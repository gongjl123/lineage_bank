-- GaussDB：先停止所有血缘实例，并完成或取消旧版的上传、校验、导入任务。
-- 在目标 schema 下执行；保留正式血缘数据和查询 V4。
BEGIN;
DO $$
BEGIN
    IF (SELECT count(*) FROM lineage_schema_version) <> 1
       OR NOT EXISTS (SELECT 1 FROM lineage_schema_version WHERE version=12) THEN
        RAISE EXCEPTION 'Expected lineage schema version 12';
    END IF;
    IF EXISTS (SELECT 1 FROM lineage_shared_records WHERE active=1 AND kind IN ('uploads','jobs')) THEN
        RAISE EXCEPTION 'Finish or cancel existing upload/import tasks before migration';
    END IF;
END $$;

CREATE TABLE lineage_upload_contents (
    storage_key TEXT PRIMARY KEY,
    owner_kind TEXT NOT NULL,
    owner_id TEXT NOT NULL,
    content BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT lineage_upload_contents_owner_fkey FOREIGN KEY (owner_kind,owner_id)
        REFERENCES lineage_shared_records(kind,id) ON DELETE CASCADE
);
CREATE INDEX lineage_idx_upload_contents_owner ON lineage_upload_contents(owner_kind,owner_id);
COMMENT ON TABLE lineage_upload_contents IS '导入文件暂存内容；每行一份文件，所属会话或任务结束后清理，不属于正式血缘数据';
COMMENT ON COLUMN lineage_upload_contents.storage_key IS '服务端生成的文件存储标识，上传会话或任务内唯一';
COMMENT ON COLUMN lineage_upload_contents.owner_kind IS '所属控制记录类型：uploads 为上传会话，jobs 为直传导入任务';
COMMENT ON COLUMN lineage_upload_contents.owner_id IS '所属上传会话或导入任务标识，与 owner_kind 共同引用控制记录';
COMMENT ON COLUMN lineage_upload_contents.content IS '上传文件的原始字节内容；按单个文件读取和校验';
COMMENT ON COLUMN lineage_upload_contents.created_at IS '文件内容暂存时间，带时区';
UPDATE lineage_schema_version SET version=13 WHERE version=12;
COMMENT ON COLUMN lineage_schema_version.version IS '已安装的基础表结构版本号；当前为13，与查询派生格式版本独立';
COMMIT;
