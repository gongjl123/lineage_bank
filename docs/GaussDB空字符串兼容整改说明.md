# GaussDB 空字符串兼容整改说明

适配目标为内网 GaussDB Kernel 503.1.0.SPC2000 及其实际兼容配置。保持内网数据库兼容模式不变，在血缘表结构、SQL 和 Java 持久化边界处理空字符串转 NULL 的差异。本轮基础结构从 V13 升至 V14，查询格式仍为 V4，接口和前端无需修改。

## 1. 已调整的内容

| 表 | 调整字段 | 缺省值含义 |
| --- | --- | --- |
| lineage_write_coordination | owner | NULL 表示没有写锁持有者 |
| lineage_query_records | code、severity、search_text | 此类查询记录没有对应的筛选值或搜索文本 |
| lineage_relations | path、business_tag | 未提供来源路径或业务标签 |
| lineage_issues | location | 未提供问题位置 |
| lineage_catalog_releases | note | 未填写目录发布备注 |

以上八列允许 NULL。主键、关系端点、文档身份、必要状态和 JSON 正文继续保留原有非空约束。完整 JSON 内部的空字符串照常保留，不对业务 JSON 进行替换。

配套处理包括：

- 获取写锁使用 `owner IS NULL`，释放写锁写入 NULL；续租、租约到期判断和旧持有者的 fencing token 校验保留。
- 可选查询索引列在 Java 写入时统一空值；增量比较及数据库摘要同时按此规则处理，避免重复导入产生无意义的更新。
- 无标签分支和全局业务标签关联按 NULL 查询。升级时也规范化查询记录中原本已允许为空的 source、target、source_parent、target_parent，保持旧数据可查。
- DQC 应用列表和业务来源汇总改用长度判断，避免 `字段 <> ''` 在 A 模式下失效；DQC 表本身不改结构、不改数据。
- 可空统计状态读取时按原接口约定转换为空字符串；页面接口结构保持不变。
- 独立验证包的 GaussDB JDBC 模板使用 `batchMode=off&reWriteBatchedInserts=true`。最终合入宿主时由宿主统一维护数据源，不自动修改宿主连接配置。

SQL 修改集中在现有 Mapper XML。没有增加业务表、线程池、定时任务或通用兼容层。

## 2. 如何执行数据库脚本

先在数据库工具中选择正确的目标 schema。同一连接内执行脚本，不能将一个事务拆到多个连接执行。

**尚未建表：**依次执行新版 `01_完整建表.sql`、`02_系统初始化.sql`、`03_湖表映射初始化.sql`，再启动新版后端。

**V13 已有数据：**停止所有使用该 schema 的血缘实例，备份后执行 `已有库升级/血缘空值兼容V13升级V14.sql`，然后使用新版后端。升级保留业务 JSON、DQC、湖表映射、发布编号和有效锁信息；不要再次执行首次初始化 SQL。查询明细较多时，规范化旧空字符串可能需要一些时间。

**已经执行旧 01，但旧 02 报错并整体回滚：**在原连接先执行 `ROLLBACK;`，执行上述 V13→V14 升级脚本，再执行新版 02、03。此路径要求原 02 没有部分提交；可先查询 `lineage_schema_version` 和 `lineage_data_state`，两表应均为空。若已存在系统状态，请按实际已提交内容核对，不清空数据强行重做。

执行后可确认：

```sql
SELECT version FROM lineage_schema_version; -- 14
SELECT id, owner, fence, lease_until FROM lineage_write_coordination;
```

程序启动只检查就绪状态，不替用户执行结构升级。已有本地业务库仍维持原状；使用最新代码启动前，也需先升级其 V13 schema。数据库与源码需配套发布；回退使用升级前数据库备份及对应源码，不能只替换旧 Java 包。

完整迁移包脚本位于 `03_数据库`；独立验证包脚本位于 `数据库`。完整迁移包的目录名称仍沿用“内网迁移交付-V13-20261109”，该名称不代表本轮数据库结构版本。

## 3. 验证范围与内网验收

本地使用 openGauss 6.0.0 的独立 A、PG 数据库辅助验证；A 模式已确认 `SELECT '' IS NULL` 为 true。使用 Hikari、2 GiB 堆运行真实 JDBC、Mapper 和 HTTP 文件上传流程，不使用 SQLite。测试数据为少量构造 JSON，不是用户业务文件。

本地检查覆盖首次安装、旧初始化失败复现、失败空库升级、PG 已有库升级保留数据、文件上传与校验、异步导入、重复导入不增加版本、raw/mapped 血缘摘要、空值筛选、DQC 应用列表、业务标签关联、重启后上传会话/已完成任务恢复，以及写锁并发竞争、续租、过期接管、旧持有者拒绝和释放后重新获取。

迁入单元测试使用 JUnit4 / Mockito，保留 `*Test.java` 命名及内网目录结构。455 项测试通过，七个模块的方法覆盖率为 100%，行覆盖率均超过 70%；交付包保留测试源码，不附覆盖率报告。

内网私有 CTP BOM 和 GaussDBV5 驱动未在本机取得，本地验证副本使用公开 Boot 依赖及 PostgreSQL 兼容驱动；这些替代依赖不进入交付包。交付源码继续使用内网 Maven 坐标。**本地通过不等于已完成 503.1.0.SPC2000 的最终验收。**

内网验收时保留以下环境信息，并用实际驱动完成上述流程，特别是批量导入和已有库升级：

```sql
SELECT version();
SHOW sql_compatibility;
SHOW behavior_compat_options;
SELECT '' IS NULL AS empty_is_null;
```

本轮不承诺覆盖该内核版本的全部兼容差异；新增差异以目标环境实际错误和可复现步骤为依据处理。
