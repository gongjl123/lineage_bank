

-- Name: dqc_obj_column; Type: Table; Schema: fsisval;

SET search_path = fsisval;
CREATE TABLE dqc_obj_column (
    id bigint DEFAULT nextval('fsisval.dqc_obj_column_id_seq'::regclass) NOT NULL,
    column_en_name character varying(100),
    column_cn_name character varying(100),
    column_attribute character varying(100),
    column_length integer,
    value_range character varying(100),
    decimal_digits integer,
    allow_null character varying(10),
    auto_increment character varying(10),
    default_value character varying(100),
    column_description character varying(1000),
    is_sensitive character varying(10),
    business_caliber character varying(255),
    technical_caliber character varying(255),
    column_version character varying(30),
    update_time timestamp(0) without time zone DEFAULT ('now'::text)::timestamp(0) without time zone,
    create_time timestamp(0) without time zone DEFAULT ('now'::text)::timestamp(0) without time zone,
    table_id bigint,
    sensitive_type character varying(10)
)
WITH (orientation=row, compression=no);
COMMENT ON TABLE dqc_obj_column IS '字段对象信息表';
COMMENT ON COLUMN dqc_obj_column.column_en_name IS '字段英文名';
COMMENT ON COLUMN dqc_obj_column.column_cn_name IS '字段中文名';
COMMENT ON COLUMN dqc_obj_column.column_attribute IS '属性';
COMMENT ON COLUMN dqc_obj_column.column_length IS '长度';
COMMENT ON COLUMN dqc_obj_column.value_range IS '取值范围';
COMMENT ON COLUMN dqc_obj_column.decimal_digits IS '小数';
COMMENT ON COLUMN dqc_obj_column.allow_null IS '允许为空';
COMMENT ON COLUMN dqc_obj_column.auto_increment IS '是否自动递增';
COMMENT ON COLUMN dqc_obj_column.default_value IS '默认值';
COMMENT ON COLUMN dqc_obj_column.column_description IS '描述';
COMMENT ON COLUMN dqc_obj_column.is_sensitive IS '是否敏感';
COMMENT ON COLUMN dqc_obj_column.business_caliber IS '业务口径';
COMMENT ON COLUMN dqc_obj_column.technical_caliber IS '技术口径';
COMMENT ON COLUMN dqc_obj_column.column_version IS '版本号';
COMMENT ON COLUMN dqc_obj_column.update_time IS '更新时间';
COMMENT ON COLUMN dqc_obj_column.create_time IS '创建时间';
COMMENT ON COLUMN dqc_obj_column.table_id IS '表对象信息表的id';
COMMENT ON COLUMN dqc_obj_column.sensitive_type IS '敏感类型';
ALTER TABLE dqc_obj_column ADD CONSTRAINT dqc_obj_column_pkey PRIMARY KEY (id);

-- Name: dqc_obj_column; Type: ACL; Schema: fsisval;

REVOKE ALL ON TABLE dqc_obj_column FROM PUBLIC;
GRANT ALL ON TABLE dqc_obj_column TO root;
REVOKE ALL ON TABLE dqc_obj_column FROM lj_gy_1_val;
GRANT ALL ON TABLE dqc_obj_column TO lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_column FROM lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_column FROM lj_gy_1_val;
GRANT ALL ON TABLE dqc_obj_column TO pl_gy_2_val;
REVOKE ALL ON TABLE dqc_obj_column FROM lj_gy_1_val;
REVOKE ALL ON TABLE dqc_obj_column FROM lj_gy_1_val;
