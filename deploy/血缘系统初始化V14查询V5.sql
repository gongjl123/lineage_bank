-- GaussDB/openGauss：首次安装的系统基础数据，基础结构14、查询格式V5。
-- 在与01_完整建表.sql相同的目标schema连接执行；随后执行03_湖表映射初始化.sql。
-- 仅供首次空库安装；已有系统不要执行。重复执行会因主键冲突整体回滚。
-- 包含系统状态、三类有效任务锁和5条空库查询记录，不包含DQC或业务JSON。
-- 代次标识由执行时的数据库时间及随机数生成，不复制本地环境的发布标识。

BEGIN;

INSERT INTO lineage_schema_version(version) VALUES (14);
INSERT INTO lineage_data_state(id,epoch,revision,document_revision,publication_id,catalog_version)
SELECT 1,identity,0,0,identity,0 FROM (SELECT 'install-' || to_char(clock_timestamp(),'YYYYMMDDHH24MISSUS')
    || '-' || floor(random()*1000000000)::bigint::text AS identity) seed;
INSERT INTO lineage_write_coordination(id,owner,fence,lease_until) VALUES (1,NULL,0,0);
INSERT INTO lineage_shared_record_locks(kind,generation) VALUES ('uploads',0),('jobs',0),('job-inputs',0);

-- 与程序空图结果一致的初始分页查询记录。
INSERT INTO lineage_query_records(id,view_name,kind,ordinal,source,target,source_parent,target_parent,code,severity,search_text,detail,content_id) VALUES
    ('raw:STATS:0','raw','STATS',0,NULL,NULL,NULL,NULL,NULL,NULL,NULL,'{"documents":0,"entities":0,"tables":0,"columns":0,"constants":0,"relations":0,"derivations":0,"table_edges":0,"column_edges":0,"external_columns":0,"external_tables":0,"issues":0,"issue_counts":{},"sql_analysis":{"relations":0,"statuses":{},"requires_review":0},"cycles":{"table":0,"column":0},"namespaces":[]}',NULL),
    ('raw:LINES:0','raw','LINES',0,NULL,NULL,NULL,NULL,NULL,NULL,NULL,'{"items":[{"id":"east","name":"EAST","documents":0,"tables":0,"columns":0},{"id":"standard","name":"STANDARD","documents":0,"tables":0,"columns":0},{"id":"std","name":"STD","documents":0,"tables":0,"columns":0},{"id":"ybt","name":"YBT","documents":0,"tables":0,"columns":0}],"lineage_view":"raw"}',NULL),
    ('mapped:STATS:0','mapped','STATS',0,NULL,NULL,NULL,NULL,NULL,NULL,NULL,'{"documents":0,"entities":0,"tables":0,"columns":0,"constants":0,"relations":0,"derivations":0,"table_edges":0,"column_edges":0,"external_columns":0,"external_tables":0,"issues":0,"issue_counts":{},"sql_analysis":{"relations":0,"statuses":{},"requires_review":0},"cycles":{"table":0,"column":0},"namespaces":[],"lineage_view":"mapped","mapping_connectivity":{"pending_source_tables":0,"pending_reasons":{},"grouped_tables":0,"original_tables":0,"business_tables":0,"matched_source_fields":0,"pending_fields":0},"original_counts":{"entities":0,"tables":0,"columns":0,"relations":0,"derivations":0}}',NULL),
    ('mapped:LINES:0','mapped','LINES',0,NULL,NULL,NULL,NULL,NULL,NULL,NULL,'{"items":[{"id":"east","name":"EAST","documents":0,"tables":0,"columns":0},{"id":"standard","name":"STANDARD","documents":0,"tables":0,"columns":0},{"id":"std","name":"STD","documents":0,"tables":0,"columns":0},{"id":"ybt","name":"YBT","documents":0,"tables":0,"columns":0}],"lineage_view":"mapped"}',NULL),
    ('mapped:MAPPING_SUMMARY:0','mapped','MAPPING_SUMMARY',0,NULL,NULL,NULL,NULL,NULL,NULL,NULL,'{"pending_source_tables":0,"pending_reasons":{},"grouped_tables":0,"original_tables":0,"business_tables":0,"matched_source_fields":0,"pending_fields":0}',NULL);

INSERT INTO lineage_query_record_order(id,ordinal) SELECT id,ordinal FROM lineage_query_records;

INSERT INTO lineage_query_state(id,format_version,epoch,revision,document_revision,catalog_version,publication_id)
SELECT id,5,epoch,revision,document_revision,catalog_version,publication_id FROM lineage_data_state WHERE id=1;

COMMIT;
