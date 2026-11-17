-- GaussDB/openGauss：基础结构V13升级至V14，查询格式保持V4。
-- 先停止所有血缘实例，在同一连接选定目标schema并备份，再执行本脚本。
-- 保留业务JSON、映射、DQC和发布编号；仅调整可缺省字段及结构版本。
-- 也适用于01已建表、02初始化失败且已回滚的空库；该场景升级后执行新版02、03。
BEGIN;
DO $$
BEGIN
    IF (SELECT COUNT(*) FROM lineage_schema_version) > 1
       OR EXISTS (SELECT 1 FROM lineage_schema_version WHERE version <> 13) THEN
        RAISE EXCEPTION 'Expected base schema V13 (or uninitialized V13 tables)';
    END IF;
END $$;

ALTER TABLE lineage_write_coordination ALTER COLUMN owner DROP NOT NULL;
ALTER TABLE lineage_query_records ALTER COLUMN code DROP NOT NULL;
ALTER TABLE lineage_query_records ALTER COLUMN severity DROP NOT NULL;
ALTER TABLE lineage_query_records ALTER COLUMN search_text DROP NOT NULL;
ALTER TABLE lineage_relations ALTER COLUMN path DROP NOT NULL;
ALTER TABLE lineage_relations ALTER COLUMN business_tag DROP NOT NULL;
ALTER TABLE lineage_issues ALTER COLUMN location DROP NOT NULL;
ALTER TABLE lineage_catalog_releases ALTER COLUMN note DROP NOT NULL;
UPDATE lineage_write_coordination SET owner=NULL WHERE length(owner)=0;
-- 同一次更新规范化检索列；source 原本已允许NULL，也用于表示全局业务标签关联。
UPDATE lineage_query_records SET
    source=CASE WHEN length(source)=0 THEN NULL ELSE source END,
    target=CASE WHEN length(target)=0 THEN NULL ELSE target END,
    source_parent=CASE WHEN length(source_parent)=0 THEN NULL ELSE source_parent END,
    target_parent=CASE WHEN length(target_parent)=0 THEN NULL ELSE target_parent END,
    code=CASE WHEN length(code)=0 THEN NULL ELSE code END,
    severity=CASE WHEN length(severity)=0 THEN NULL ELSE severity END,
    search_text=CASE WHEN length(search_text)=0 THEN NULL ELSE search_text END
WHERE length(source)=0 OR length(target)=0 OR length(source_parent)=0 OR length(target_parent)=0
   OR length(code)=0 OR length(severity)=0 OR length(search_text)=0;
UPDATE lineage_relations SET path=NULL WHERE length(path)=0;
UPDATE lineage_relations SET business_tag=NULL WHERE length(business_tag)=0;
UPDATE lineage_issues SET location=NULL WHERE length(location)=0;
UPDATE lineage_catalog_releases SET note=NULL WHERE length(note)=0;

COMMENT ON COLUMN lineage_write_coordination.owner IS '当前写租约持有者的操作编号；NULL表示已释放';
COMMENT ON COLUMN lineage_query_records.code IS '按记录类型复用的筛选编码；问题记录为问题编码，业务记录可为业务标签，其余缺省为NULL';
COMMENT ON COLUMN lineage_query_records.severity IS '按记录类型复用的筛选状态；问题记录为INFO/WARNING/ERROR，业务分支和诊断为标签状态，BUSINESS_LINK为DIRECT/PROVEN模式；缺省为NULL';
COMMENT ON COLUMN lineage_query_records.search_text IS '按记录类型预计算的搜索文本，用于中文、对象名、SQL及问题等关键词筛选；缺省为NULL';
COMMENT ON COLUMN lineage_relations.path IS '来源在加工逻辑中的原始路径；用于定位SQL或条件分支；缺省为NULL';
COMMENT ON COLUMN lineage_relations.business_tag IS '来源对应的业务标签文本；未提供时为NULL';
COMMENT ON COLUMN lineage_issues.location IS '问题位置描述，例如文档JSON路径或血缘对象位置；缺省为NULL';
COMMENT ON COLUMN lineage_catalog_releases.note IS '本次目录发布的说明或备注；缺省为NULL';

UPDATE lineage_schema_version SET version=14 WHERE version=13;
COMMIT;
