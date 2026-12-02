# 血缘工程与 val-app 写法对齐

2026-10-31 最新迁入方式：代码已直接对齐 `com.icbc.val` 和内网公共类型，使用[源码增量迁入清单](VAL_APP_MODEL_MIGRATION.md)。原独立返回体转换、embedding/接入 profile、LineageModuleConfig 和 LineageHostResultAdvice 已取消。本文下方这些旧接入描述仅为历史记录，不再作为操作步骤；现有业务接口约定继续有效。

2026-10-31 模块名称与职责归位：本工程现在只包含 `val-web`、`val-start`、`val-infrastructure`、`val-domain`、`val-common`、`val-app`、`val-api`，顺序和名称与参考工程根 POM 对应；各模块目录、artifactId、依赖及工具路径一起更新。原 `lineage-embedding` 已从 reactor 和源码根目录移除，组件加载配置为 `val-start` 中的 `com.icbc.lineage.start.config.LineageModuleConfig`，返回体处理为 `val-web` 中的 `com.icbc.lineage.web.advice.LineageHostResultAdvice`；测试按相同职责归位。宿主返回体工厂模板也归入 `integration/val-app/val-web`。

独立工程保留 `com.icbc.lineage` groupId、Java 包前缀和父项目 `lineage-bank`，不安装覆盖内网 `com.icbc.val:val-*` 制品；实际源代码合入宿主时再按宿主包名和已有公共类处理。本次仅工程结构调整，不改变业务 API、存储表名或内存快照。下文 P15～P19 的旧模块名称和验证数量是历史记录，当前状态见[统一计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)文首。

2026-10-28 P18 更新：根据用户提供的三张结构图再次对照真实源码，确认此前“对齐”范围说明不够准确：独立接口仍是裸 JSON，真实内网返回体只在迁入模板生效，Controller 也仍承担查询编排。本轮已补齐默认 `PlainResult`、异常/过滤器、前端解析，并新增 API 查询契约及 app 实现。最新结果以[统一计划 P18](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)及本文末尾为准，以下 P15–P17 是历史记录。

2026-10-28 P17 收尾：就绪有效期、短协调超时及连接归还保护已补齐，205 项开发测试、宿主模板检查和 9 项独立 openGauss 检查通过。第三方依赖、日志和前端未调整；当前 8770 已运行 `cf2185be12c5`，原有数据核对通过。当前范围、证据及暂缓项见[统一执行计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)。下方 P15/P16 记录保留为历史证据。

2026-10-28 更新：[统一计划 P15](JAVA_REQUIREMENTS_EXECUTION_PLAN.md) 的模块路径和类命名对齐已完成，193 项开发测试、7 模块覆盖率、宿主模板及独立启动检查通过。逐模块依据、实际目录和保留差异见本文末尾。P15 阶段验证包为 `c13eee48372e...`；下方 2026-10-27 内容保留为此前返回体、异常、日志和依赖调整的阶段记录。

后续 P16 已完成该包的实际数据库及页面验收：P16 收尾时 8770 已加载该包，19 项隔离检查、17 项原数据只读接口和 2 项只读页面检查通过，原有数据保持。当前进度与证据见[统一执行计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)，以下 P15“待重启”描述仅表示该阶段结束时的历史状态。

日期：2026-10-27。参考工程为 `../val-app/val-app`，本轮仅修改 `lineage-bank`。完整双实例写入、刷新验证按用户要求暂缓；部署实施、数据库主备切换及真实宿主迁入不在本轮范围。

后续版本更新：已按用户要求优先沿用宿主明确的共享版本，并完成新的构建与只读内容核对，见[依赖版本对齐](VAL_APP_DEPENDENCY_ALIGNMENT.md)。本页下方的包摘要保留为工程写法调整阶段证据，不是最新依赖组合的包。

## 参考与实施取舍

| 方面 | 参考源码 | 本轮处理 |
| --- | --- | --- |
| 返回体 | `val-common/.../PlainResult.java` | common 层提供类型明确的 `code/msg/result` 返回体；模板通过统一工厂使用宿主实际类型，覆盖 MVC 及两个提前拒绝的过滤器，独立页面继续使用原有数据结构 |
| 业务异常 | `val-common/.../exception/BizException.java`、`val-api/.../RequirementException.java` | 统一错误码与异常基类，保留现有参数异常继承关系、HTTP 状态及校验明细 |
| 异常边界 | `val-web/.../GlobalExceptionHandler.java`、`RequirementExceptionHandler.java` | 血缘范围内处理业务、请求绑定、数据库及未知异常；底层信息进入服务日志，不返回给客户端 |
| 注解日志 | `val-web/.../audit/annotation/OperationAudit.java`、`OperationAuditAspect.java` | 使用血缘操作注解及 Spring MVC 拦截器，统一记录操作、结果、耗时、发布版本；提供宿主日志接入口 |
| 依赖管理 | 根 POM 及各模块 POM | 保持 Java 17、Boot 3.2.3、Druid 1.2.16，父 POM 管理版本；app/infrastructure 显式依赖 SLF4J API，独立启动模块提供兼容驱动，宿主模板排除默认日志实现 |
| 模块职责 | common/api/domain/app/infrastructure/web/start | 保留现有七层及可选 embedding 模块；协议适配放 web/embedding，不把宿主私有依赖引入领域算法 |

注解日志是应用操作记录，不能冒充已经进入 val-app 的审计表。异步接口的 202 表示已受理，任务最终结果仍按任务 ID 查询。正式迁入时须从宿主可信登录上下文取得操作者，并接入现有审计服务；不使用客户端自报身份。独立模块不复制宿主登录、SM4、CTP、MyBatis 或其他无业务用途的依赖。

Boot 3 的血缘代码继续使用 `jakarta.validation`；参考工程部分代码仍用 `javax.validation`，不直接复制。参考 POM 的不同 Boot/validation 版本、旧测试依赖和重复依赖也不作为新增依赖的理由。实际宿主依赖收敛需在具备内网 BOM 的环境核对。

## 执行清单

- [x] 保存当前工程源码与参考工程源码摘要，保留此前未提交的工作区改动。
- [x] 类型化宿主返回体、错误码及业务异常。
- [x] 补齐异常边界和注解操作日志。
- [x] 核对依赖、同 schema 配置、初始化索引及接入模板。
- [x] 完成构建、针对性回归及宿主模板隔离检查。
- [x] 更新进度与交接清单，明确已完成和暂缓项。

证据目录：`var/engineering-alignment-20261027`。历史 156 项测试和内存测量属于上一版包；本轮包需单独记录构建与回归，不能直接沿用上一版包的完整容量结论。

## 实际代码与行为

- common 新增不可变 `PlainResult`、`LineageErrorCode` 及 `BizException`。原有上传与数据校验异常继承统一基类，同时继续属于 `IllegalArgumentException`，保留业务层已有的捕获规则。
- web 的 `ApiExceptionHandler` 仅处理血缘 Controller。业务异常保留 HTTP 状态，数据校验继续返回 issues；新增稳定错误码。格式损坏、缺参数或参数类型错误返回 400，注解业务校验返回 422，框架的 405/406/413/415 等状态和相关响应头继续保留。未知异常返回 500，数据库异常返回 503；这两类响应不再返回底层异常消息。
- 导入文档及上传清单增加 Jakarta Bean Validation，文件名为空、内容缺失等情况在业务执行前拒绝。直传字节限制、并发准入、落盘和异常释放逻辑保持；默认 16 MiB、每 JVM 一个名额。
- 宿主响应工厂 `ResponseEnvelopeFactory` 让 Controller 与过滤器共用返回类型。模板使用真实 `com.icbc.val.common.PlainResult`，避免重复包装；字符串响应使用正确转换器序列化，资源下载及无内容状态不包装。已有分页结构留在 result 内，快照版本头和 202/409/413/429 等 HTTP 含义保留。
- `LineageOperation` 覆盖导入、校验、条线调整、删除、上传及配置预览、发布、还原等操作。MVC 拦截器在异常适配和响应完成后记录实际状态；202 为 ACCEPTED，受理不等于后台任务成功。另检查 Controller 是否正常完成，宿主登录拦截器以 HTTP 200/code 555 提前拒绝时记录 NOT_COMPLETED，避免误报成功。日志接收端故障只影响日志记录，不改变业务响应。只读搜索不逐条记录操作日志，避免扩大高频查询开销。
- 现有 `System.Logger` 和 Commons Logging 统一为 SLF4J，保留内存阶段、租约、任务与清理事件。新增日志接口没有数据库表、后台线程或查询词缓存。
- 异步任务准备失败、执行结果和快照刷新诊断统一对外错误口径：保留可操作的参数、状态冲突与业务提示，存储及未知异常使用通用消息，内部详情写服务日志；刷新失败继续保留最后一份已提交快照。

旧接口的数值错误码和 `SNAPSHOT_REFRESHING`、`INLINE_*` 等已有错误码继续保留；新增业务异常使用 `LINEAGE_*`。独立接口增加部分业务错误的 code 字段，数据库失败移除原先的 error 字段；客户端不应依赖内部错误字符串。未将全部业务图结果机械改为 Java Bean，也未改动图算法、快照生命周期和持久化事务流程。

## 同 schema 与依赖交接

迁移模板继续使用 `primaryDataSource`、同一业务 schema 和 `lineage_` 表/索引前缀。显式初始化时仓储会创建六个引用列索引，额外提供 [SQL 核对模板](../integration/val-app/sql/lineage-reference-indexes.sql)；本轮没有对数据库执行该脚本或其他结构变更。

宿主池需要独立核对实际超时配置；血缘自建池的 Druid 修复不作用于复用的主池。宿主仍使用已批准的 GaussDB 驱动，嵌入依赖不传递独立启动的 PostgreSQL 兼容驱动。日志实现和公共依赖版本由宿主父 POM 收敛，不导入另一套 CTP BOM。包含模板源码的宿主构建使用 `-Plineage`，运行时用 `LINEAGE_ENABLED` 控制注册，两者职责不同。

后期交接顺序：

1. 迁入 common/domain/api/infrastructure/app/web 及可选 embedding 业务依赖，保留宿主唯一启动入口。
2. 合并两个配置类、properties 和 POM 片段，核对真实 schema、表前缀、共享上传目录及宿主池；首次初始化和存量索引核对另行安排。
3. 将前端基地址与宿主 `result` 封装、登录令牌和版本头约定对齐，413/429 显示清晰提示，写入不自动重放。
4. 从可信登录上下文接入权限与正式审计，按任务 ID 区分异步受理和任务完成。
5. 在具有内网 BOM 的环境完成宿主构建、依赖收敛和合并负载验证。本机模板隔离检查只验证适配行为。

真实 val-app 未改动，未进行部署实施或数据库主备切换。全量双实例写入、刷新容量继续按用户要求暂缓；未来恢复时须明确采用的新包及重新固定的接口基准，现有准备脚本仍固定历史第八阶段包，不能自动当成对本轮新包的验证。

## 验证结果与包版本

`mvn -o install` 全模块构建通过，**170 项测试，0 失败、0 异常、0 跳过**，原有覆盖率门禁保持通过。新增回归覆盖返回体字段、统一异常继承与状态、HTTP/异步任务/刷新诊断的内部错误隐藏、请求绑定与 Jakarta 校验、注解日志的成功/失败/异步受理及 HTTP 200 登录拦截、日志接收端异常隔离、宿主现有全局异常处理和接口不受影响，以及内容缺失时不改变文档或发布版本。

宿主模板检查只读编译真实 val-app 的六个 common 源文件，验证实际 `PlainResult` 类型和内容序列化、避免重复包装、模块关闭、宿主池复用及路径隔离，以及 MVC、快照过滤器和直传过滤器的返回。单元及模板隔离检查使用临时 SQLite；本轮未连接或写入 openGauss，不将这些结果作为 GaussDB 兼容性或容量验收。

依赖树核对通过：PostgreSQL 兼容驱动存在于独立启动包，嵌入依赖树不包含该驱动；独立包仅一份 Logback binding，宿主模板排除该默认日志实现。前端一致性与导入进度两个检查通过。

本轮独立包 SHA-256：`d3a27da4da59f9a7684a90ff6b53ba54a6e68426419395b357ba580aaeea6b7c`。包保存在 `var/verification-artifacts`，构建、模板结果、依赖树和源码快照由[本轮核对记录](../var/engineering-alignment-20261027/verification.json)关联。此前内存与容量数据仍对应各阶段的历史包；本轮未重新进行全量容量测量。

收尾只读观察：8770 未监听，8769 由一个既有 Python 进程监听，不属于本轮 Java 测试。没有启停这些服务。原 Windows 数据库和原运行包继续按历史摘要核对；端口观测记录为现场状态，不将监听等同于本轮启动了原服务。

## 2026-10-28 P15：逐模块目录、类命名与职责对齐

本次完整扫描真实内网工程的七个模块路径、Java 类名、POM 及资源清单，再抽查 `objtable/checkobjects`、`requirement`、公共异常、注解审计及启动配置的调用链。参考工程共 920 个主 Java 文件、273 个测试 Java 文件；模块分布如下。此前只完成了返回体等约定，并不能代表内部包路径已经一致，本次补齐这部分。

| 内网模块 | 主源码 / 测试文件 | 实际参考路径（省略 `src/main/java/com/icbc/val/`） |
| --- | --- | --- |
| val-api | 191 / 3 | `api/objtable/ObjTableService.java`、`param/ObjTableParam.java`、`dto/ObjTableDTO.java`；`api/requirement/param/TaskQueryParam.java` |
| val-app | 128 / 108 | `app/api/impl/checkobjects/ObjTableServiceImpl.java`、`app/api/impl/requirement/RequirementTaskQueryServiceImpl.java` |
| val-common | 49 / 13 | `common/PlainResult.java`、`common/util/StringUtil.java`、`common/exception/BizException.java` |
| val-domain | 180 / 10 | `domain/model/objtable/ObjTableDO.java`、`domain/model/objtable/repository/ObjTableRepository.java` |
| val-infrastructure | 279 / 72 | `infrastructure/objtable/repository/impl/ObjTableRepositoryImpl.java`，各业务 converter 及 entity/mapper 目录 |
| val-web | 83 / 67 | `web/controller/checkobjects/ObjTableController.java`、`web/exception/GlobalExceptionHandler.java`、`web/audit/annotation/OperationAudit.java`、`web/audit/aspect/OperationAuditAspect.java` |
| val-start | 10 / 0 | `start/Application.java`、`start/config` |

上表 Param/DTO 的相对路径承接同一行 `api/objtable/`。内网并非所有业务名都完全一致：例如 API 用 `objtable`，实现和 Controller 用 `checkobjects`；血缘业务统一用 `lineage`，沿用层级和类职责。内网测试同时存在 `testX` 和 `XTest`，本工程统一选择后者。

### 已落地的目录与名称

下表省略根包 `com.icbc.lineage`。完整的 117 个既有 Java 文件迁移关系见[旧新路径映射](../var/module-alignment-20261028/mapping.json)。本次保留此前未提交改动，并另存迁移前源码快照。

| 模块 | 当前包路径及代表类型 | 具体变化 |
| --- | --- | --- |
| lineage-api | `api.lineage.LineageService`、`LineageImportJobService`、`LineageUploadService`；`param.LineageImportParam`、`LineageUploadManifestParam` 等；`dto.LineageImportJobDTO` | 新增三项应用服务契约；Controller 的请求参数独立为 `*Param`；上传/任务异常放业务 API 包。仓储及持久模型移入 domain |
| lineage-app | `app.api.impl.lineage.LineageServiceImpl`、`LineageImportJobServiceImpl`、`LineageUploadServiceImpl`；`app.config.LineageSchedulingConfig` | 原 `LineageStore`、`ImportJobs`、`UploadSessions` 按内网 ServiceImpl 命名并实现接口；内部写事务和共享文件协作保留在同一业务包 |
| lineage-domain | `domain.model.lineage`；`catalog`、`graph`、`exception` 子包；`repository.LineageRepository` | 领域/持久模型、不可变快照和仓储契约归位；领域层不依赖 api/app/infrastructure |
| lineage-infrastructure | `infrastructure.lineage.repository.impl.LineageRepositoryImpl`；`converter.LineageDocumentConverter`、`parser`、`validator`、`sql`、`loader`；`infrastructure.config.LineageStorageConfig` | 原 JDBC 仓储及 JSON 适配类按实现/转换职责命名，去掉对 api 的依赖；保留原有事务、批量 JDBC 和数据库行为 |
| lineage-web | `web.controller.lineage.LineageController`、`LineageCatalogController`；`exception.LineageExceptionHandler`；`filter`、`advice`、`response`、`utils`；`audit.annotation/model/interceptor` | Controller 只注入 API 服务契约；请求参数不再内嵌；过滤器、响应和日志适配按职责分目录 |
| lineage-common | `common.util.DigestUtils`、`common.exception.LineageStorageException`，原 `PlainResult`、`error`、`BizException` | 纯工具和基础技术异常归位，不依赖上层业务 |
| lineage-start | `start.Application` | 与内网启动入口层级一致，保留显式 `com.icbc.lineage` 根包扫描；IDE 需更新旧启动类配置 |
| lineage-embedding | `embedding.config.LineageEmbeddingConfig`、`embedding.advice.LineageHostResultAdvice` | 可选宿主入口单独分目录；桥接模板、类存在条件和扫描路径同步 |

每个模块增加了说明职责的 `package-info.java`。当前为 88 个主 Java 类型文件、8 个包说明文件、46 个测试类和 1 个用于响应范围验证的 Controller 夹具。测试夹具放在实际 `web.controller.lineage` 范围，仅存在于 test 源码；正式响应处理范围没有为测试而扩大。

### 兼容与保留差异

- 独立根命名空间和 Maven 模块名仍为 `com.icbc.lineage` / `lineage-*`；真实 val-app 合入留到后期。共享数据源与调度配置留在可复用模块，避免宿主依赖独立 start 模块或第二个启动入口。
- 参数及领域模型继续用 Java 17 不可变 record/集合，保留 `dataset_id`、`target_line`、`preview_token`、`last_modified` 等 JSON 名称及校验分组。异步直传响应改由 `LineageImportJobDTO` 表达，仍为原来的 `{id}` 和 HTTP 202。
- 图、快照、导入批次等对象表达业务计算及共享状态，不统一改名为 `*DO`；只有实际持久实体才适合该后缀。仓储继续用已验证的批量 JDBC，未为目录形式补无用途的 Mapper/Entity 或引入 MyBatis。
- 保留构造器注入和现有事务/生命周期；不机械复制参考工程中的字段注入、`javax.validation` 或私有 CTP 依赖。宿主模式复用实际 `com.icbc.val.common.PlainResult`，独立页面的原有响应形式保持。
- POM 仅随职责调整：api 显式声明已有 Jackson；日期序列化测试依赖随持久模型测试移入 domain；infrastructure 移除 api 依赖；Surefire 从 `test*.java` 改为 `*Test.java`。最终包的 **54 个第三方 JAR 与 P14 逐字节一致**，没有引入或升级外部依赖。
- 原日志分类使用 `com.icbc.lineage` 及子包前缀，迁移后继续覆盖新类。操作注解、响应状态和 `X-Lineage-Publication` 等协议头保持。前端及所有既有配置/测试资源与迁移前摘要一致。

### 本轮验证和交付

1. 独立构建目录执行 JDK 17 / Maven 3.8.6 离线全模块 `install`：**193 项测试，0 失败、0 异常、0 跳过**。46 个测试类全部执行；7 模块方法覆盖率 100%，行覆盖率最低 92.18%，原门禁未降低。新增回归保护拆出参数的 JSON 名称、不可变列表、快照复用及存储异常原因保留。
2. 路径检查通过：包名与路径、顶层类名与文件名一致；全部旧文件有新落点；活动源码、工具及接入模板不残留旧全限定类名；领域/API/仓储没有反向引用，模块依赖无环。全部主源码的字符串常量差异仅为调整后的 Spring 扫描包名。
3. 宿主模板使用真实 val-app 六个 common 源文件只读编译：启用/关闭开关、宿主池复用、同 schema 表前缀、真实 PlainResult、防重复包装、路径隔离、MVC 与两个提前拒绝过滤器均通过。真实 val-app 全模块源码、资源和 POM 摘要与开始时一致。
4. 最终 JAR 的 `start.Application` 完成一次私有空 SQLite 的随机本地端口启动并正常退出；校验包内新入口、各模块 class 与构建目录一致且无旧类路径。16 个 Java 辅助工具编译、32 个 Python 工具语法检查通过，未执行其数据库演练。工具编译所需的诊断库仅用于其 classpath，不改变应用依赖。
5. 上述 SQLite/MockMvc 检查属于开发回归，不代表 GaussDB、双活或容量验收。真实 openGauss 仅使用只读事务核对 Java/Python 各 1,556 份文档摘要，与 P13 基线一致；没有执行数据库结构变更、数据写入或主备切换。

新包：[lineage-bank-c13eee48372e.jar](../var/verification-artifacts/lineage-bank-c13eee48372e.jar)，SHA-256：`c13eee48372e520a0de8681700d40b8893a17d1e64cf97c4c434cc0e6f149fa9`。原本地启动脚本的私有配置已指向该归档包，`-CheckOnly` 通过，下一次正常重启加载。收尾观察 8770 当前运行 P14 包（build `1.0.0-SNAPSHOT@2026-10-27T16:39:21.111Z`），本轮没有启停该应用，统计及发布版本与已记录基线一致。

证据：[回归/产物汇总](../var/module-alignment-20261028/verification.json)、[完整成功构建日志](../var/module-alignment-20261028/build-final-3.log)、[结构检查](../var/module-alignment-20261028/structure-verification.json)、[宿主模板结果](../var/val-bridge-l37taemi/result.json)。本轮完成模块结构对齐，Word 新需求、就绪与协调超时改进、正式宿主迁移和双活容量保持此前安排。

## 2026-10-28 P18：结构图复核与默认返回协议

以 `val-app/val-app` 的实际源码为依据，复核全部模块的文件、包路径和 POM，并检查 `ObjTableController → ObjTableService → ObjTableServiceImpl → ObjTableRepository → ObjTableRepositoryImpl` 调用链、公共异常及返回类型。结构图能说明总体分工，但不能替代源码：例如本机参考工程没有图中文字所述的 `val-web/service` 目录，不能据图补出空的业务层；其 entity/mapper 为 infrastructure 顶层共享目录，RepositoryImpl 按业务包组织。

### 本轮发现与调整

| 模块 | 核查结论与当前处理 |
| --- | --- |
| common | 真实内网类是 `com.icbc.val.common.PlainResult`，成功码为字符串 `0`，字段为 `code/msg/result`。独立 `common.PlainResult` 提供同协议及 `buildSuccessResult`，不冒充宿主类；不复制整个宿主 common 或伪造私有 Maven 制品。 |
| api | 补充 `api.lineage.LineageQueryService`。与内网 Service 契约一样返回业务数据，不把 Web 返回体传进应用层。现有 Param/DTO 包保持；查询结果是动态图数据，暂不机械生成大量内容相同的 DTO。 |
| app | 新增 `app.api.impl.lineage.LineageQueryServiceImpl`，承接 18 项查询的 raw/mapped 选择、业务标签筛选、查询预算、证据范围和结果编排，复用请求已固定的快照。 |
| domain | 图算法、不可变快照、持久模型与 Repository 契约继续放 `domain.model.lineage`。不依赖 Web、Spring MVC 或宿主返回体；计算对象不改名为数据库 Entity/DO。 |
| infrastructure | 批量 JDBC、转换、解析、校验、SQL 分析和加载职责仍在本层。当前实现无需 MyBatis，不为目录外观新增 Mapper 或重复 Entity；本轮没有修改表结构、SQL 或事务机制。 |
| web | 两个业务 Controller 显式返回 `PlainResult<T>`；一般查询只委托 API Service。异常处理和两个过滤器的提前拒绝使用同一外层。HTTP 202/400/409/413/429/503 等状态保持，分页和校验明细留在 result。 |
| start | 唯一独立入口仍为 `start.Application`。增加前端共享 `response.js`，查询及上传共同解包，识别 HTTP 200 的非成功业务码；资源版本号同步更新。 |
| embedding / integration | 模板仍直接引用真实 `com.icbc.val.common.PlainResult`，把独立结果转换一次；已经是宿主结果则直接返回。取消两个过滤器中不再需要的旧 `host-result-envelope` 开关，避免成功和提前拒绝采用不同协议。 |

返回协议变化示例：

```json
{"code":"0","msg":"success","result":{"documents":1556}}
```

HTTP 409 的业务冲突或版本等待仍为非 2xx，外层 code 表达业务原因，msg 用于展示，result 保留旧 detail、issues、版本等明细。异步任务的结果会是 `外层 result → 任务对象 → result`，后一个是任务本身的执行结果，并非重复套壳。前端在边界解包一次，保留任务内部 result 和版本信息。HTTP 200/code 555 等宿主业务失败也会抛出可展示错误，不当作上传或查询成功。

`/api/schema/{name}` 使用 `@LineageRawResponse`，按 `application/schema+json` 返回原始 JSON Schema；迁入 advice 同样绕过它。资源下载和无内容状态保持既有语义。统一范围为已声明的血缘业务接口及其异常/过滤器，未接管宿主其他业务的错误页面或登录接口。

### 与真实宿主仍有的差异

- **当前独立应用没有直接依赖 val-common 制品。** 它使用同协议的 `com.icbc.lineage.common.PlainResult`；迁入模板使用宿主真实类。这是独立运行与后期嵌入的明确边界，不能再把“同协议”描述成“当前全部使用内网类”。本机尚无完整内网 BOM/制品环境。
- 当前 `BizException` 保留现有继承及 HTTP 状态；宿主异常基类和部分 HTTP 200 错误处理习惯不同。迁入联合检查应确认异常优先级，不能为写法一致破坏上传、版本等待与重试语义。
- 当前列表是 offset 分页，结果中的 `items/total/offset/revision` 保留。宿主 `PlainPage` 的页码/页大小语义不同，本轮不强换分页协议。
- `LineageOperation` 及日志接入口保留；真实宿主的登录身份、权限和审计落库尚未迁入。现有主数据库驱动和 Log4j/CTP 组合仍由宿主控制，本轮没有新增/升级依赖。

### 验证与协议交接

208 项开发测试、7 模块既有覆盖率门禁通过。新增查询服务回归保护 raw/mapped、业务证据范围、非法查询及固定快照；Web 回归检查默认返回体，宿主模板以真实六个 common 源文件检查类型、单次转换和原始 Schema。四组前端脚本检查通过，包含 HTTP 200 业务失败、上传 XHR、异步任务内部结果与读后写版本。维护客户端 `tools/catalog-maintenance.py` 同步解包，仍保留先预览再发布的约束。

实际虚拟机 `openGauss 6.0.0` 的隔离单 JVM 检查通过，包含 10 项启动/接口/页面总检查，以及 19 项 Playwright 页面场景；全部测试写入仅在带所有权标记的临时 schema，结束后清理。Java/Python 既有各 1,556 份文档摘要及 Java 发布版本保持。测试不代表商业 GaussDBV5、完整宿主、双活或容量验收。

54 个第三方 JAR 与 P17 逐字节一致，70 个测试 class 和测试依赖未进入运行包；1,279 份参考内网源码、资源和 POM 摘要未变。原有阶段验证脚本及报告保留历史版本语义，不应直接对 P18 新协议运行；本轮可复现入口和证据见 [P18 汇总](../var/p18-contract-structure-20261028/verification.json)。本轮没有实施 Word 新需求、数据库主备切换或部署方案。

## 2026-10-28 P19：领域模型、类型化响应与逐类迁移目录

本轮依据真实内网 920 个主 Java 文件，区分 domain 的 DO、api 的 DTO/Param、infrastructure 的 Entity/Mapper、web 的页面 VO，以及 app/infra 各自的转换器。真实工程没有发现 BO，不凭截图新建这一层。DO 不只表示数据库行；当前血缘保留 JDBC Repository，不增加空 Entity/Mapper 或 ORM 依赖。

已将三个领域对象命名为 `LineageDocumentDO`、`LineageStoredDocumentDO`、`LineageSharedRecordDO`，两类枚举移入领域 `enums`。固定业务返回使用 73 个 DTO/辅助模型，API 接口、app 实现和 Controller 同步类型；健康检查组装也下沉到查询服务。转换器位于 `app/api/impl/lineage/converter`，仅转换本次请求结果，不复制完整图缓存。DTO 使用 Java 17 record 保持明确不可变字段；共享快照、紧凑图和压缩原文的设计保留，未机械照搬 Lombok `@Data`。动态 JSON、计数字典、事务载荷和错误兼容适配中的 Map 按职责保留。

完整的 165 个主源码类、当前目录、职责和未来 val-app 落点见 [模型与迁移目录清单](VAL_APP_MODEL_MIGRATION.md)。这是一份迁移准备清单，真实 val-app 仍未改动；独立版返回体仍是本地同协议类，宿主真实 PlainResult 的接入通过已有模板验证，实际合入时再复用宿主公共类。

本轮 `clean verify`：212 项测试通过，322 组契约样例保护字段名、分页、嵌套及 null/缺失区别；7 模块方法覆盖 100%，最低行覆盖 92.19%。宿主桥接与四组前端检查通过。54 个第三方 JAR 与 P18 一致，84 个测试 class 未进入运行包，1,279 份参考内网文件摘要未变。

隔离 openGauss 6.0.0 的 10 项检查与 19 项页面场景通过，临时资源已清理；本机 8770 已运行 `fbd28eae608d`，原 1,556 文档及只读页面核对通过。历史容量探针仅同步类型并编译，不恢复容量、双活、主备切换或 Word 新需求。过程与产物证据见 [P19 汇总](../var/p19-typed-contracts-20261028/verification.json)。
