# 独立血缘项目改造与同 schema 迁移准备记录

2026-10-31 最新迁入方式：代码已直接对齐 `com.icbc.val` 和内网公共类型，使用[源码增量迁入清单](VAL_APP_MODEL_MIGRATION.md)。原独立返回体转换、embedding/接入 profile、LineageModuleConfig 和 LineageHostResultAdvice 已取消。本文下方这些旧接入描述仅为历史记录，不再作为操作步骤；现有业务接口约定继续有效。

2026-10-31 结构更新：模块目录及 artifactId 已与内网七个 `val-*` 对应，额外接入模块已归入 `val-start` 和 `val-web`。独立 groupId/包前缀仍为 `com.icbc.lineage`，真实宿主暂未合入。请以[迁入模板当前说明](../integration/val-app/README.md)和[工程对齐记录](VAL_APP_ENGINEERING_ALIGNMENT.md)文首为准；以下旧模块名称、接入方式和包号属于历史阶段记录。

日期：2026-10-26。当前继续完善独立的 `lineage-bank`。val-app 是现有内网参考项目，实际迁入放在后期；届时按用户确定的同一 schema 方案，采用 `lineage_` 表及索引前缀。

2026-10-27 当前更新：已进一步对齐宿主返回体、异常、注解日志及依赖，新增使用真实 `PlainResult` 的配置类，详见[工程对齐记录](VAL_APP_ENGINEERING_ALIGNMENT.md)。本轮未启停原服务；收尾 8770 未监听、8769 有既有 Python 进程监听，保持现状。后文测试数、运行状态和虚拟机连接情况均为此前阶段记录，不作为当前状态。全量双实例写入、刷新容量按用户要求暂缓。

独立项目的请求保护、可配置存储前缀及接口路径已完成，并准备了可选迁移模块和桥接模板。参考 val-app 中本轮临时新增的接入代码已撤回，POM 已按本轮修改前备份逐字节恢复，原有其他改动保留。本轮测试使用隔离数据库；现有 8770 继续运行原包。

后续更新：按用户要求不展开部署实施，继续独立项目的代码优化。原始 JSON 已改为不可变压缩内容、按需还原，最终 140 项 Java 测试通过；新旧包全量原文对照与双 JVM 验证通过，见[第二阶段内存记录](MEMORY_PHASE2_ORIGINAL_JSON.md)。下文 134 项测试及包摘要为此前请求保护和迁移准备阶段的证据。

最新：图记录紧凑化、投影临时数据释放及 1,556 文档全量操作已在[第三阶段](MEMORY_PHASE3_GRAPH_RECORDS.md)验证，143 项测试通过。数据库主备切换已按用户要求排除，不再作为当前待办；参考 val-app 继续保持原状。

## 1 已完成的改动

| 环节 | 实现 |
| --- | --- |
| JSON 直传 | 三个直传接口共用每 JVM 一个名额，默认 16 MiB，完整限量读取后才进入 Jackson 和业务代码 |
| 请求内存 | 使用 16 KiB 缓冲区落盘，覆盖无 Content-Length、分块传输及合法 JSON 后追加大量内容的情况 |
| 超限与忙碌响应 | 413 表示内容超限，429 表示名额已占用；不排队保存整批内容；暂不接收压缩直传，返回 415 |
| 临时输入 | 使用 DELETE_ON_CLOSE 文件句柄及 finally 清理；成功、拒绝和异常均释放名额 |
| 同 schema 存储 | 血缘表和显式索引使用可配置前缀；宿主管理模式缺少前缀时，在连接数据库前拒绝启动 |
| 数据源 | 独立项目仍使用自己的池；迁移模板支持显式复用 `primaryDataSource`，仓储不关闭共享池 |
| 接口路径 | Controller 和快照过滤器支持独立 API 前缀及 context path，过滤器只处理血缘接口 |
| 响应格式 | 嵌入模式返回 `code/msg/result`，成功码沿用 val-app 的字符串 `0`，保留 HTTP 状态及版本响应头 |
| 后台调度 | 血缘内部持有独立的三线程控制调度器，不注册为宿主默认 TaskScheduler 候选 |
| 双实例 | 保留数据库租约、执行令牌、版本同步、共享上传、提交标记和失联任务接管 |

限额通过配置调整。网页文件上传继续使用单文件 64 MiB、逻辑批次 512 MiB、全局暂存 1 GiB；val-app 原有 multipart 100MB 配置保持原值。16 MiB 是直传输入的初始设置，不是 Java 堆占用的上限。更大批次走逐文件落盘上传。

临时文件使用 `java.io.tmpdir`，目标容器应给它可写的磁盘空间。请求读取超时还需结合目标代理及 Servlet 容器配置验证；当前字节限额不会自行中断底层一直无数据返回的阻塞读取。

## 2 后期迁移模板

新增普通 JAR 模块 [lineage-embedding](../lineage-embedding/pom.xml)，作为后期迁移的适配准备。当前独立启动模块不依赖、也不加载它。

以下文件保存在血缘项目的 [integration/val-app](../integration/val-app/README.md)，当前没有放入真实 val-app：

- [LineageModuleConfiguration](../integration/val-app/val-start/src/main/java/com/icbc/val/start/config/LineageModuleConfiguration.java)：未来条件注册模块并复用主数据源。
- [lineage-module.properties](../integration/val-app/val-start/src/main/resources/lineage-module.properties)：未来嵌入模式的配置示例。
- [pom-profile.xml](../integration/val-app/pom-profile.xml)：未来合入宿主 POM 的可选 profile 片段，沿用宿主 GaussDB 驱动，兼容性留待目标环境验证。

模板正式迁入后，才使用构建时 `-Plineage`、运行时 `LINEAGE_ENABLED=true` 等开关。真实 val-app 目前没有新增该 profile，也没有改变全局上传配置、主数据源实现、登录拦截器和公共线程池。

内网项目主连接池上限为每实例 20。未来模板设计为共享这 20 个连接，不另加独立项目默认的 8 连接 Druid 池；两实例仅按主池计算，上限合计为 40。这是后期合并时的资源方案，当前独立血缘仍沿用自己的数据源。合并后的连接竞争及容量留待联合压测。

## 3 后期同 schema 配置与初始化方案

默认命名示例：

```text
业务schema.lineage_schema_version
业务schema.lineage_documents
业务schema.lineage_payloads
业务schema.lineage_data_state
业务schema.lineage_shared_records
```

空的 `lineage.database.schema` 会通过宿主连接查询 `current_schema()`。如果原业务 SQL 显式限定了其他 schema，应将 `LINEAGE_DB_SCHEMA` 配成那个实际业务 schema，并核对后再初始化。代码不会自动把用户名当成 schema。

以下配置和操作顺序供后期正式迁入使用，当前不应用到参考 val-app：

```properties
LINEAGE_ENABLED=true
LINEAGE_DB_SCHEMA=实际业务schema
LINEAGE_DB_TABLE_PREFIX=lineage_
LINEAGE_UPLOAD_DIR=两个实例共同挂载的血缘上传目录
LINEAGE_INITIALIZE_SCHEMA=false
LINEAGE_INLINE_JSON_MAX_BODY_SIZE=16MB
LINEAGE_INLINE_JSON_MAX_CONCURRENT_REQUESTS=1
```

操作顺序：

1. 备份原库和已有血缘文件，核对目标 schema、前缀及数据库账号权限。
2. 在血缘项目执行 `mvn -o install`，安装父 POM、业务模块及嵌入模块；在具备内网依赖的环境中为 val-app 执行 `mvn -Plineage package`。
3. 在维护窗口由单个实例使用 `LINEAGE_INITIALIZE_SCHEMA=true` 创建前缀表。完成后恢复为 `false`，两个日常实例只校验现有表结构。首次初始化账号需具备相应 DDL 权限。
4. 名称字典和表映射可用 `LINEAGE_NAME_DICTIONARY_FILE`、`LINEAGE_MAPPING_FILE` 首次初始化；有效 JSON 通过上传导入迁入。
5. 核对文档、配置版本、典型血缘及两个实例的发布版本，再接入正式入口。

已有独立 Java 库使用的无前缀表不会被自动重命名、复制或合并到宿主表。尤其不能将宿主已有的 `documents` 或 `schema_version` 当作血缘表。现有独立应用保留空前缀兼容；宿主共享模式强制非空前缀。

关闭模块可设 `LINEAGE_ENABLED=false`；血缘表与共享文件应随既定备份策略保留。此次没有执行正式数据库迁移或发布。

## 4 后期页面和权限接入方案

未来模板的 API 为 `/api/lineage/**`，结合参考项目 context path 后为 `/icbc/val/api/lineage/**`；当前独立应用仍默认使用 `/api/**`。后期前端通过原项目请求封装传递 `Admin-Token`、读取 `result`，并保持以下约定：

- 转发、读取 `X-Lineage-Epoch`、`X-Lineage-Revision` 和 `X-Lineage-Publication`。
- 后续查询带 `X-Lineage-Min-Revision`；409 且 `code=SNAPSHOT_REFRESHING` 时等待后重试读取。
- 写请求不自动重放；后台任务按原任务 ID 继续查询。
- 413 提示分批或使用文件上传，429 提示稍后再试。

未来将按现有 `CommonInterceptor` 的全路径规则接入登录。导入、删除及配置维护的细粒度操作权限届时按宿主实际权限体系对接，本轮保持参考项目的权限规则。

正式前端、菜单和页面对接属于后期迁移范围，当前保持独立血缘页面。内网完整依赖仓库和正式前端目录无需作为本轮独立项目改造的前置条件。

## 5 本地验证和证据

最终结果与发布包摘要记录在 [verification.json](../var/embedding-execution-20261026/verification.json)。构建日志为 [final-build.log](../var/embedding-execution-20261026/final-build.log)。

最终 `mvn -o install` 通过，134 项 Java 测试全部通过，无失败、异常或跳过。最终包的双 JVM HTTP 演练及迁移桥接模板的隔离验证均通过，具体证据目录由上述 JSON 记录。

Java 测试覆盖同 schema 同名表隔离、缺前缀时连接前拒绝、显式数据源选择、共享池生命周期、调度器候选隔离、请求超限、并发拒绝和异常释放，以及已有业务回归。现有覆盖率检查随 `mvn -o install` 执行。

两个独立 JVM 的 HTTP 演练使用 context path `/icbc/val`、API 前缀 `/api/lineage` 和表前缀 `lineage_`，在隔离 SQLite 中预建同名宿主表，再验证上传、提交、跨实例读取、旧基线保护、配置发布、杀进程接管、重启收敛、413/429 和原业务表保留。数据仅为 4 份小文档，每 JVM 最大堆 1 GiB；请求边界使用 4096 字节阈值验证，不代表默认 16 MiB 或合并负载容量压测。恢复演练仍使用提前隔离库时间戳的方式触发接管。

本节记录旧桥接方案的验证方式。当前桥接模板与转发命令已删除，使用 [check-val-source-integration.py](../tools/check-val-source-integration.py) 验证直接源码合入，参考项目保持只读。

曾对参考 val-app 做只读基线构建探查，发现本地缺少 CTP 私有 BOM；没有替换其内网依赖。按澄清后的范围，完整宿主构建、前端和合并回归统一留到正式迁移时进行，当前不作为独立项目完成的阻塞项。

## 6 虚拟机核查

发现运行中的 VMware Ubuntu 虚拟机，IP `192.168.127.128`，配置为 8 vCPU、8GB 内存；22 和 5432 端口可达。现有 SSH 密钥未能登录，控制台未取得可用的已登录会话。5432 端口可达不能证明数据库产品、版本或读写兼容性。

提供可用的虚拟机登录方式及隔离测试数据库后，可用于 Linux 文件操作、容器和普通数据库读写验证。其 8GB 配置仍需结合实际可用内存与数据库占用安排负载，不能据此宣称两套全量实例及原业务的生产容量达标。真实主备切换仍为未实测。

血缘项目变更保留在工作区，尚未提交 Git。参考 val-app 已恢复为本轮修改前状态；逐字节恢复校验和移出文件清单见[恢复记录](../var/embedding-execution-20261026/val-reference-restoration.json)。
