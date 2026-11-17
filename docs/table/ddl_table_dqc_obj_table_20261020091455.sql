

-- Name: dqc_obj_table; Type: Table; Schema: fsisval;

SET search_path = fsisval;
CREATE TABLE dqc_obj_table (
    id bigint DEFAULT nextval('fsisval.dqc_obj_table_id_seq'::regclass) NOT NULL,
    table_code character varying(100),
    table_en_name character varying(100),
    table_cn_name character varying(100),
    field_count bigint,
    db_type character varying(100),
    belong_app character varying(100),
    description character varying(1000),
    db_schema character varying(100),
    business_domain character varying(100),
    table_version character varying(30),
    manage_department character varying(30),
    update_time timestamp(0) without time zone DEFAULT ('now'::text)::timestamp(0) without time zone,
    create_time timestamp(0) without time zone DEFAULT ('now'::text)::timestamp(0) without time zone,
    is_use character varying(10)
)
WITH (orientation=row, compression=no);
COMMENT ON TABLE dqc_obj_table IS '表对象信息表';
COMMENT ON COLUMN dqc_obj_table.table_code IS '表编号';
COMMENT ON COLUMN dqc_obj_table.table_en_name IS '表英文名称';
COMMENT ON COLUMN dqc_obj_table.table_cn_name IS '表中文名称';
COMMENT ON COLUMN dqc_obj_table.field_count IS '字段数';
COMMENT ON COLUMN dqc_obj_table.db_type IS '数据库类型';
COMMENT ON COLUMN dqc_obj_table.belong_app IS '所属引用';
COMMENT ON COLUMN dqc_obj_table.description IS '功能描述';
COMMENT ON COLUMN dqc_obj_table.db_schema IS '环境/数据库名称(分区/ownner/schema)';
COMMENT ON COLUMN dqc_obj_table.business_domain IS '业务域';
COMMENT ON COLUMN dqc_obj_table.table_version IS '版本号';
COMMENT ON COLUMN dqc_obj_table.manage_department IS '管理部门';
COMMENT ON COLUMN dqc_obj_table.update_time IS '更新时间';
COMMENT ON COLUMN dqc_obj_table.create_time IS '创建时间';
COMMENT ON COLUMN dqc_obj_table.is_use IS '是否正在使用 Y-是，N-否';
ALTER TABLE dqc_obj_table ADD CONSTRAINT dqc_obj_table_pkey PRIMARY KEY (id);

-- Name: dqc_obj_table; Type: ACL; Schema: fsisval;

REVOKE ALL ON TABLE dqc_obj_table FROM PUBLIC;
GRANT ALL ON TABLE dqc_obj_table TO root;
REVOKE ALL ON TABLE dqc_obj_table FROM lj_gy_1_val;
GRANT ALL ON TABLE dqc_obj_table TO lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_table FROM lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_table FROM lj_gy_1_val;
GRANT ALL ON TABLE dqc_obj_table TO pl_gy_2_val;
REVOKE ALL ON TABLE dqc_obj_table FROM lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_table FROM lj_gy_1_val;
