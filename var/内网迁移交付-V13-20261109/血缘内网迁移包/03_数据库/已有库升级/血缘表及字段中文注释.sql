-- 血缘模块表及字段中文注释（GaussDB/openGauss）。
-- 适用：基础存储结构版本 14、查询派生格式 V5，共 22 张血缘表、119 个字段。
-- 在目标 schema 完成建表/升级后执行；已有库也可执行，可重复更新注释。
-- 先通过 JDBC currentSchema 或同一连接的 search_path 选择目标 schema，例如：
-- SET search_path TO fsisval;
-- 使用自定义表前缀时，将本文件中的 lineage_ 替换为实际前缀。
-- 本文件只设置数据库注释，不修改业务数据、字段结构、索引或应用版本。
-- 不包含由内网维护的 dqc_obj_table、dqc_obj_column 两张表。

BEGIN;

-- 一、基础结构与文档
COMMENT ON TABLE lineage_schema_version IS '血缘模块基础表结构版本；用于启动时校验数据库结构与代码是否匹配';
COMMENT ON COLUMN lineage_schema_version.version IS '已安装的基础表结构版本号；当前为14，与查询派生格式版本独立';
COMMENT ON COLUMN lineage_schema_version.created_at IS '该基础表结构版本的登记时间';

COMMENT ON TABLE lineage_documents IS '已导入JSON文档登记表；保存文件身份、内容摘要、所属应用及原始/标准化载荷引用';
COMMENT ON COLUMN lineage_documents.id IS '文档唯一标识；用于更新、删除及关联加工定义和血缘关系';
COMMENT ON COLUMN lineage_documents.line IS '导入范围标识；当前为应用与目标schema生成的scope_摘要键，兼容历史条线值';
COMMENT ON COLUMN lineage_documents.filename IS '导入文件名或目录上传时的相对路径';
COMMENT ON COLUMN lineage_documents.hash IS '原始JSON文件内容摘要；用于判断内容相同跳过及内容变更';
COMMENT ON COLUMN lineage_documents.original_key IS '原始JSON载荷键，关联lineage_payloads.key';
COMMENT ON COLUMN lineage_documents.normalized_key IS '标准化JSON载荷键，关联lineage_payloads.key';
COMMENT ON COLUMN lineage_documents.issues IS '文档解析与校验问题列表，JSON数组';
COMMENT ON COLUMN lineage_documents.updated_at IS '该文档最近一次持久化更新的时间';
COMMENT ON COLUMN lineage_documents.application IS '导入所属应用编码，取自已发布DQC元数据的belong_app，例如FSIS';
COMMENT ON COLUMN lineage_documents.import_schema IS 'JSON血缘对象的导入目标schema；多目标schema文档可为空，不是存储本表的数据库schema';
COMMENT ON COLUMN lineage_documents.identity_version IS '文档身份规则版本；用于区分历史条线身份与应用/schema范围身份';

COMMENT ON TABLE lineage_payloads IS '文档内容载荷表；分别保存原始JSON与标准化JSON，供文档下载、重建和发布计算使用';
COMMENT ON COLUMN lineage_payloads.key IS '载荷唯一键；通常为original:文档ID:内容摘要或normalized:文档ID:内容摘要';
COMMENT ON COLUMN lineage_payloads.data IS 'JSON内容的UTF-8字节；original保存原始输入，normalized保存系统标准化文档';

-- 二、原始血缘结果
COMMENT ON TABLE lineage_entities IS '原始血缘实体表；保存表、字段和常量节点，可由已导入文档重新生成';
COMMENT ON COLUMN lineage_entities.id IS '血缘节点唯一标识；表和字段标识包含应用/schema及对象名，常量使用系统生成标识';
COMMENT ON COLUMN lineage_entities.type IS '节点类型：table表、column字段、constant常量';
COMMENT ON COLUMN lineage_entities.parent_id IS '所属表节点ID；字段节点关联lineage_entities.id，表和常量通常为空';
COMMENT ON COLUMN lineage_entities.detail IS '节点完整属性，JSON对象；包含名称、限定名称、定义/引用状态等';

COMMENT ON TABLE lineage_derivations IS '字段加工定义表；记录一个目标字段的来源集合、加工逻辑及所属文档';
COMMENT ON COLUMN lineage_derivations.id IS '加工定义唯一标识，由文档与加工序号生成';
COMMENT ON COLUMN lineage_derivations.document_id IS '所属文档ID，关联lineage_documents.id';
COMMENT ON COLUMN lineage_derivations.ordinal IS '该加工在文档加工列表中的序号，从0开始';
COMMENT ON COLUMN lineage_derivations.target IS '目标字段节点ID，关联lineage_entities.id';
COMMENT ON COLUMN lineage_derivations.detail IS '加工定义完整内容，JSON对象；包含来源列表、transform_logic、脚本及元信息';

COMMENT ON TABLE lineage_relations IS '原始血缘来源关系表；一条记录对应一个加工定义中的一个来源，保留来源路径与业务标签';
COMMENT ON COLUMN lineage_relations.id IS '来源关系唯一标识，由文档、加工序号和来源序号生成';
COMMENT ON COLUMN lineage_relations.document_id IS '所属文档ID，关联lineage_documents.id';
COMMENT ON COLUMN lineage_relations.derivation_id IS '所属加工定义ID，关联lineage_derivations.id';
COMMENT ON COLUMN lineage_relations.source IS '来源字段或常量节点ID，关联lineage_entities.id';
COMMENT ON COLUMN lineage_relations.target IS '目标字段节点ID，关联lineage_entities.id';
COMMENT ON COLUMN lineage_relations.source_ordinal IS '该来源在所属加工sources列表中的序号，从0开始';
COMMENT ON COLUMN lineage_relations.path IS '来源在加工逻辑中的原始路径；用于定位SQL或条件分支；缺省为NULL';
COMMENT ON COLUMN lineage_relations.business_tag IS '来源对应的业务标签文本；未提供时为NULL';
COMMENT ON COLUMN lineage_relations.detail IS '来源关系完整内容，JSON对象；包含逻辑路径、SQL分析判断和业务归属等依据';

COMMENT ON TABLE lineage_issues IS '血缘解析、校验及构图问题表；保存问题编码、级别、定位与补充依据';
COMMENT ON COLUMN lineage_issues.id IS '系统生成的问题记录唯一标识';
COMMENT ON COLUMN lineage_issues.code IS '问题编码，例如SQL_ANALYSIS_FALLBACK、EXTERNAL_SOURCE、CYCLE';
COMMENT ON COLUMN lineage_issues.severity IS '问题级别：INFO提示、WARNING警告、ERROR错误';
COMMENT ON COLUMN lineage_issues.document_id IS '问题关联的文档标识；全局构图问题可为空';
COMMENT ON COLUMN lineage_issues.location IS '问题位置描述，例如文档JSON路径或血缘对象位置；缺省为NULL';
COMMENT ON COLUMN lineage_issues.message IS '可供页面展示的问题说明';
COMMENT ON COLUMN lineage_issues.data IS '问题补充信息，JSON对象；可包含目标、来源、逻辑路径和判断原因';

-- 三、映射、中文名称及目录版本
COMMENT ON TABLE lineage_fsis_table_mappings IS '物理湖表到业务表的映射明细；用于生成mapped视图，原始raw血缘仍保留';
COMMENT ON COLUMN lineage_fsis_table_mappings.source_table IS '源物理表的规范化标识，可包含所属应用及schema';
COMMENT ON COLUMN lineage_fsis_table_mappings.target_table IS '映射后业务表的规范化标识，可包含所属应用及schema';
COMMENT ON COLUMN lineage_fsis_table_mappings.source_sheets IS '该映射的来源工作表名称列表，JSON数组，用于展示映射依据';

COMMENT ON TABLE lineage_catalog_releases IS '当前生效元数据目录；保存中文名称及DQC配置，成功发布后仅保留当前版本';
COMMENT ON COLUMN lineage_catalog_releases.version IS '当前元数据目录版本号，供lineage_data_state.catalog_version引用';
COMMENT ON COLUMN lineage_catalog_releases.payload IS '当前版本目录内容，JSON对象；包含名称字典、元数据及配置指纹，湖表映射直接从映射表读取';
COMMENT ON COLUMN lineage_catalog_releases.summary IS '当前配置的数量、来源和指纹等摘要信息，JSON对象';
COMMENT ON COLUMN lineage_catalog_releases.note IS '本次目录发布的说明或备注；缺省为NULL';
COMMENT ON COLUMN lineage_catalog_releases.created_at IS '当前目录配置的发布时间';
COMMENT ON COLUMN lineage_catalog_releases.mapping_initialized_at IS '湖表映射来源的初始化时间，允许为空；实际映射内容直接从映射表读取';

-- 四、数据发布、写协调与任务恢复
COMMENT ON TABLE lineage_data_state IS '当前已提交血缘数据版本状态；将文档、元数据目录与发布编号关联，供实例同步和查询一致性检查';
COMMENT ON COLUMN lineage_data_state.id IS '状态单例主键，固定为1';
COMMENT ON COLUMN lineage_data_state.epoch IS '数据代次标识；与版本号共同识别当前数据系列';
COMMENT ON COLUMN lineage_data_state.revision IS '整体数据发布版本；血缘或目录发布后递增，未变化操作保持原版本';
COMMENT ON COLUMN lineage_data_state.document_revision IS '文档及其血缘内容版本；文档变化时递增，仅目录变化时可保持';
COMMENT ON COLUMN lineage_data_state.publication_id IS '当前成功发布的唯一编号；用于区分同号版本及验证查询结果属于同次发布';
COMMENT ON COLUMN lineage_data_state.catalog_version IS '当前生效的元数据目录版本，关联lineage_catalog_releases.version；0表示尚无元数据发布，湖表映射可直接读取';

COMMENT ON TABLE lineage_write_coordination IS '跨实例全局写入协调表；通过租约和递增编号串行化发布，阻止已过期执行者提交';
COMMENT ON COLUMN lineage_write_coordination.id IS '写协调单例主键，固定为1';
COMMENT ON COLUMN lineage_write_coordination.owner IS '当前写租约持有者的操作编号；NULL表示已释放';
COMMENT ON COLUMN lineage_write_coordination.fence IS '每次取得写租约时递增的编号；提交和续租需匹配，用于拒绝旧执行者';
COMMENT ON COLUMN lineage_write_coordination.lease_until IS '写租约到期的Unix时间戳，单位毫秒；0表示无有效租约';

COMMENT ON TABLE lineage_operation_publications IS '操作提交确认表；与业务数据同事务记录操作已完成及其版本，供任务恢复和防止重复提交';
COMMENT ON COLUMN lineage_operation_publications.operation_id IS '已完成操作的唯一编号；通常对应导入任务或发布操作，与写租约owner一致';
COMMENT ON COLUMN lineage_operation_publications.epoch IS '该操作完成时的数据代次标识';
COMMENT ON COLUMN lineage_operation_publications.revision IS '该操作完成时的整体数据发布版本；未变化操作可沿用已有版本';
COMMENT ON COLUMN lineage_operation_publications.document_revision IS '该操作完成时的文档及血缘内容版本';
COMMENT ON COLUMN lineage_operation_publications.catalog_version IS '该操作完成时使用的元数据目录版本';
COMMENT ON COLUMN lineage_operation_publications.publication_id IS '该操作对应的已提交发布唯一编号';
COMMENT ON COLUMN lineage_operation_publications.created_at IS '操作完成确认记录的登记时间';

COMMENT ON TABLE lineage_shared_records IS '跨实例共享控制记录；保存上传会话、任务输入、任务状态/结果及共享存储身份';
COMMENT ON COLUMN lineage_shared_records.kind IS '记录类别：jobs导入任务、job-inputs任务输入、uploads上传会话、storage共享存储身份；与id组成主键';
COMMENT ON COLUMN lineage_shared_records.id IS '该类别下的记录唯一编号；与kind组成主键';
COMMENT ON COLUMN lineage_shared_records.version IS '记录更新版本号；更新或删除时校验旧版本，防止并发覆盖';
COMMENT ON COLUMN lineage_shared_records.payload IS '该类别的控制内容，JSON对象；任务状态、执行者、文件清单和结果等保存在其中';
COMMENT ON COLUMN lineage_shared_records.active IS '活动标记：1为进行中或占用暂存额度，0为非活动记录；具体业务状态见payload';
COMMENT ON COLUMN lineage_shared_records.reserved_bytes IS '该记录预留的暂存容量，单位字节；用于限制活动上传和任务输入的总容量';
COMMENT ON COLUMN lineage_shared_records.updated_at IS '最近更新时间，使用数据库时钟的Unix时间戳，单位毫秒';
COMMENT ON COLUMN lineage_shared_records.expires_at IS '记录可过期清理的Unix时间戳，单位毫秒；0表示不设置过期时间，活动记录不按此字段直接清理';

COMMENT ON TABLE lineage_shared_record_locks IS '共享记录分类锁；创建记录时按类别串行检查数量及字节额度，避免多实例同时超额登记';
COMMENT ON COLUMN lineage_shared_record_locks.kind IS '需要协调的共享记录类别，与lineage_shared_records.kind对应';
COMMENT ON COLUMN lineage_shared_record_locks.generation IS '加锁时递增的协调计数；通过更新该行取得分类写锁';

-- 五、按需查询派生表（可从基础文档、映射及元数据重新生成）
COMMENT ON TABLE lineage_query_nodes IS 'mapped映射视图节点查询表；保存已发布的表、字段和常量展示及搜索信息';
COMMENT ON COLUMN lineage_query_nodes.id IS '映射后节点的规范标识；供图查询与别名解析使用';
COMMENT ON COLUMN lineage_query_nodes.type IS '节点类型：table表、column字段、constant常量';
COMMENT ON COLUMN lineage_query_nodes.parent_id IS '字段所属的映射后表节点ID，逻辑关联本表id；表和常量通常为空';
COMMENT ON COLUMN lineage_query_nodes.sort_key IS '节点列表的稳定排序键；配合id用于排序及分页';
COMMENT ON COLUMN lineage_query_nodes.search_terms IS '预计算的节点搜索文本，包含名称、中文名称或相关别名等检索信息';
COMMENT ON COLUMN lineage_query_nodes.detail IS '映射后节点的完整展示属性，JSON对象';

COMMENT ON TABLE lineage_query_edges IS 'mapped映射视图聚合连线查询表；按表级或字段级汇总上下游关系，供按需展开血缘图';
COMMENT ON COLUMN lineage_query_edges.id IS '聚合连线唯一标识，由起点与终点生成';
COMMENT ON COLUMN lineage_query_edges.level IS '连线层级：table表级，column字段级';
COMMENT ON COLUMN lineage_query_edges.source IS '上游节点的映射后规范ID，逻辑关联lineage_query_nodes.id';
COMMENT ON COLUMN lineage_query_edges.target IS '下游节点的映射后规范ID，逻辑关联lineage_query_nodes.id';
COMMENT ON COLUMN lineage_query_edges.value_edge IS '是否参与值血缘追踪：1是、0否；字段级值关系由SQL/逻辑分析判断，表级连线设为1';
COMMENT ON COLUMN lineage_query_edges.detail IS '聚合连线完整属性，JSON对象；包含依据条数、映射依据数量及来源范围等';

COMMENT ON TABLE lineage_query_aliases IS '血缘节点别名对照表；将原始对象或别名ID解析为mapped视图中的规范节点';
COMMENT ON COLUMN lineage_query_aliases.id IS '可被解析的原始节点或别名ID';
COMMENT ON COLUMN lineage_query_aliases.canonical IS '对应的映射后规范节点ID，逻辑关联lineage_query_nodes.id';

COMMENT ON TABLE lineage_query_records IS '原始raw与映射mapped视图的分页查询明细；保存血缘依据、加工定义、问题、业务标签分支及统计等已发布结果';
COMMENT ON COLUMN lineage_query_records.id IS '查询记录唯一标识，格式为视图:记录类型:序号；属于可重建派生标识';
COMMENT ON COLUMN lineage_query_records.view_name IS '血缘视图：raw原始技术视图、mapped业务映射视图';
COMMENT ON COLUMN lineage_query_records.kind IS '记录类型：EVIDENCE血缘依据、DEFINITION加工定义、ISSUE问题、MAPPING_STATUS待匹配字段、STATS统计、LINES范围列表、MAPPING_SUMMARY映射汇总、BUSINESS_SUMMARY标签汇总、BUSINESS_NODE标签相关节点、BUSINESS_BRANCH业务分支、BUSINESS_DIAGNOSTIC标签诊断、BUSINESS_PLAN标签查询计划、BUSINESS_LINK标签与依据关联';
COMMENT ON COLUMN lineage_query_records.ordinal IS '查询记录生成序号；按生成流程递增，用于标识和分页排序，业务类记录可共用序号序列，重建后可变化';
COMMENT ON COLUMN lineage_query_records.source IS '来源或业务查询上下文标识；具体含义由kind决定，可为空，不统一作为节点外键';
COMMENT ON COLUMN lineage_query_records.target IS '目标节点或业务查询对象标识；BUSINESS_LINK为关联的EVIDENCE记录ID，具体含义由kind决定，可为空';
COMMENT ON COLUMN lineage_query_records.source_parent IS '来源字段所属表节点ID等父级范围，用于按表筛选血缘依据；可为空';
COMMENT ON COLUMN lineage_query_records.target_parent IS '目标字段所属表节点ID等父级范围，用于按表筛选加工及业务明细；可为空';
COMMENT ON COLUMN lineage_query_records.code IS '按记录类型复用的筛选编码；问题记录为问题编码，业务记录可为业务标签，其余缺省为NULL';
COMMENT ON COLUMN lineage_query_records.severity IS '按记录类型复用的筛选状态；问题记录为INFO/WARNING/ERROR，业务分支和诊断为标签状态，BUSINESS_LINK为DIRECT/PROVEN模式；缺省为NULL';
COMMENT ON COLUMN lineage_query_records.search_text IS '按记录类型预计算的搜索文本，用于中文、对象名、SQL及问题等关键词筛选；缺省为NULL';
COMMENT ON COLUMN lineage_query_records.detail IS '本条明细的JSON内容；未拆分时为完整内容，存在content_id时与共享片段合并后还原完整结果';
COMMENT ON COLUMN lineage_query_records.content_id IS '可选共享片段ID，逻辑关联lineage_query_contents.id；为空表示明细全部保存在detail中';

COMMENT ON TABLE lineage_query_contents IS '查询大字段共享内容表；将重复的较大SQL逻辑或标签明细按内容去重，由query_records引用';
COMMENT ON COLUMN lineage_query_contents.id IS '共享JSON片段UTF-8内容的SHA-256摘要，64个十六进制字符';
COMMENT ON COLUMN lineage_query_contents.detail IS '共享字段片段，JSON对象；当前拆分logic、transform_logic及部分标签/诊断列表，达到1KiB才共享';

COMMENT ON TABLE lineage_query_state IS '当前查询投影发布状态；标记查询数据格式及对应业务版本，确保按需查询读取同次完整发布';
COMMENT ON COLUMN lineage_query_state.id IS '查询状态单例主键，固定为1';
COMMENT ON COLUMN lineage_query_state.format_version IS '查询派生数据格式版本；当前为5，与基础结构版本14独立';
COMMENT ON COLUMN lineage_query_state.epoch IS '查询结果对应的数据代次，应与lineage_data_state.epoch一致';
COMMENT ON COLUMN lineage_query_state.revision IS '查询结果对应的整体数据发布版本，应与lineage_data_state.revision一致';
COMMENT ON COLUMN lineage_query_state.document_revision IS '查询结果对应的文档及血缘内容版本，应与lineage_data_state.document_revision一致';
COMMENT ON COLUMN lineage_query_state.catalog_version IS '查询结果对应的元数据目录版本，应与lineage_data_state.catalog_version一致';
COMMENT ON COLUMN lineage_query_state.publication_id IS '查询结果对应的发布唯一编号，应与lineage_data_state.publication_id一致';

COMMENT ON TABLE lineage_upload_contents IS '导入文件暂存内容；每行一份文件，所属会话或任务结束后清理，不属于正式血缘数据';
COMMENT ON COLUMN lineage_upload_contents.storage_key IS '服务端生成的文件存储标识，上传会话或任务内唯一';
COMMENT ON COLUMN lineage_upload_contents.owner_kind IS '所属控制记录类型：uploads 为上传会话，jobs 为直传导入任务';
COMMENT ON COLUMN lineage_upload_contents.owner_id IS '所属上传会话或导入任务标识，与 owner_kind 共同引用控制记录';
COMMENT ON COLUMN lineage_upload_contents.content IS '上传文件的原始字节内容；按单个文件读取和校验';
COMMENT ON COLUMN lineage_upload_contents.created_at IS '文件内容暂存时间，带时区';

COMMENT ON TABLE lineage_query_record_order IS '查询记录当前分页顺序；与查询内容在同一发布事务中更新';
COMMENT ON COLUMN lineage_query_record_order.id IS '查询记录ID，逻辑关联lineage_query_records.id';
COMMENT ON COLUMN lineage_query_record_order.ordinal IS '本次发布生成的分页序号；只在这张小表中维护顺序变化';
COMMENT ON COLUMN lineage_query_records.id IS '查询记录唯一标识；依据及业务记录优先使用逻辑身份摘要，其他记录保留序号标识；属于可重建派生数据';
COMMENT ON COLUMN lineage_query_records.ordinal IS '记录内容最近写入时的生成序号；V5当前分页顺序以lineage_query_record_order.ordinal为准';

COMMIT;
