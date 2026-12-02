# Java 双实例一致性与任务恢复实现

更新日期：2026-10-28。对应 Java schema 9、cluster protocol 1。

本文记录应用改造，早期部署步骤作为历史参考保留；部署实施不属于当前工作。原始问题及内存第一阶段结果分别见 [分析方案](PRODUCTION_MEMORY_AND_HA_PLAN.md) 和 [内存优化记录](MEMORY_PHASE1_IMPLEMENTATION.md)。真实 GaussDB 主备切换演练按约定排除，双活与容量专项继续暂缓。2026-10-28 P17 已补齐下述就绪时效及短协调操作超时，通过 205 项开发测试和独立 openGauss 小样本检查，详见[统一计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)。

## 2026-10-27 应用双活复核

本次按两个应用实例同时接收请求、连接同一写库和同一 schema 复核当前代码。结论是已有应用双活所需的主要协同机制，但仍有代码补强项和未完成的容量验证，不能记为生产双活验收完成。本节只做代码及既有证据复核，没有修改运行代码、启动测试进程或访问数据库；下文早期环境及测试记录保留为历史。

当前模型为“双实例查询、任一实例可以申请写入、全局串行发布”。写入权按操作获取，不是永久指定 A 为写节点、B 为备用节点。数据库租约、递增令牌、事务内版本校验和提交标记共同保护发布；任务及上传会话保存在数据库。这个模型适合当前全量构图的实现，不提供两个全量写入任务同时发布的吞吐能力。

| 复核项 | 当前结论及后续处理 |
| --- | --- |
| 就绪判断 | 旧实现只检查 `stale` 和 `refresh_error`，后台检查阻塞时旧结果可能长期保持就绪。P17 已补单调时钟有效期，默认 30 秒过期；开发回归与独立 openGauss 阻塞/恢复检查通过，具体语义见第 4 节。 |
| 协调操作超时 | P17 已为版本、租约和任务协调补单条 SQL、临时连接网络时限及 Druid 单次借用等待限制；不缩短整个导入和全量加载的网络时限。实际 openGauss/兼容驱动的超时、恢复及池状态还原检查通过；正式商业 GaussDBV5 与宿主池联合确认仍留待迁入阶段。 |
| 写后读 | 每个 JVM 有自己的图，默认每 5 秒探测版本，另加加载和构图时间。单次 GET 固定快照；携带最低版本头可拒绝旧结果并由调用端等待重试。未带版本要求的查询允许短暂读到旧版本，不能表述为所有请求立即强一致。迁入 val-app 后要接续这套协议，并适配 `code/msg/result` 返回体和 API 路径。 |
| 请求重试 | 上传会话原固定任务 ID 保留；2026-10-28 的 P14 已为异步直传 `/import-jobs` 增加可选 `Idempotency-Key`：键和请求摘要随 jobs 原子登记，同键同内容返回原 ID，不同内容 409；终态至少保留 24 小时，不受最近 20 条历史提前清除。已通过隔离组件及 MockMvc，尚未做本包真实双 JVM 验收。未带键、同步导入及重新归属仍无本轮请求幂等保障；全局限额和内容去重仍不能代替幂等键。 |
| 共享文件 | 必须真正共用上传及任务输入存储，两个容器各自同名的本地目录不满足要求。现有存储标记可识别目录身份不一致，但不是运行中的存储可用性探针。后期接入时需验证跨实例读写和文件发布语义。 |
| 内存和限额 | 每个实例各持有完整图，更新或刷新时存在新旧图重叠；双活不会平分一份图的内存。直传 JSON 名额是每 JVM 限额，活动任务和上传暂存额度则由数据库控制全局限额。后期还要计算与 val-app 共用堆、连接池时的竞争。 |
| 接管时间 | 工作者失联判断默认 120 秒，接管还包括扫描、重新执行或提交核对的时间，不能承诺实例退出后任务无等待完成。已有故障演练覆盖范围见下方证据。 |

验证边界：此前 [openGauss 小数据双 JVM 演练](../var/cluster-rehearsal-opengauss-ljs1jtn_/result.json)通过跨实例上传、提交、回滚、版本收敛和等待写锁任务的进程退出后接管；[全量双 JVM 只读结果](../var/cluster-rehearsal-opengauss-http-read-4gvq_hxr/result.json)覆盖每实例 1,556 份文档、合计 288 次查询且无错误。应用运行于 Windows JVM，数据库为虚拟机中的 openGauss 6.0.0。这些结果不替代最新包、正式 GaussDBV5 驱动和合入 val-app 后的联合验收。最新日志隔离构建的 174 项测试通过，见 [构建记录](../var/logging-alignment-20261027/verification.json)，并未因此重做全部双实例场景。

用户于 2026-10-28 明确选择先做直传任务幂等，P14 已完成应用代码和开发回归，见[统一执行计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)；所有会清理共享任务的实例均需包含 P14 才能成立其历史保留契约，旧包不识别该标记。就绪新鲜度及短协调操作超时仍是下一项，尚未自动实现。全量“一实例写入、另一实例刷新”的容量验证继续暂缓；数据库主备切换仍排除，部署实施不展开。日志版本兼容问题单独跟踪于 [依赖对齐记录](VAL_APP_DEPENDENCY_ALIGNMENT.md)。

## 1 实现结果

| 原问题 | 当前处理 |
| --- | --- |
| 两个 JVM 各自基于旧快照写库，覆盖对方变更 | 数据库写租约、递增 fencing token、事务内锁定及完整版本比较；每次写入前刷新基线 |
| B 实例一直返回 A 导入前的数据 | 默认每 5 秒探测版本，按一致读事务加载文档和配置，构图成功后原子替换快照 |
| 同一次请求混用新旧图 | GET 请求固定使用同一不可变快照，并返回实际加载的版本头 |
| 提交后跳到尚未刷新的实例 | 页面保存成功结果中的最低版本，查询携带版本要求；实例未达到时返回 409，页面等待后重查 |
| 上传会话、后台任务仅存在本机内存 | 会话和任务元数据持久化到数据库；文件放在共享目录，另一实例可继续处理 |
| COMMIT 成功但响应丢失，被当成失败重导 | 业务提交与 operation marker 同事务保存；结果不确定时进入 reconciling，恢复后先核对 marker |
| 重启后任务永久 running | 数据库时间判断工作者失联，CAS 更换工作者令牌后接管；原工作者不能继续有效提交 |
| 未变化导入任务恢复时覆盖了后续更新 | 未变化任务也提交完成 marker，恢复只返回已提交结果，不重放 |
| 暂存状态、任务列表持续积累 | 全局最多 1 个活动任务、4 个活动上传会话，暂存总量受限；本机任务缓存及任务历史有界，定时分批清理过期输入 |

全局单写用于串行发布完整图。两个实例都能接收请求及提供查询，不表示同时执行两次全量构图可以提高写入吞吐。

## 2 数据库协议

新增控制表 `data_state`、`write_coordination`、`operation_publications`、`shared_record_locks` 和 `shared_records`。原业务表和基础配置继续保留。

版本包含 `epoch`、`revision`、`documentRevision`、`catalogVersion`、`publicationId`。刷新比较完整标识，可以发现版本倒退和同号发布变化。数据库恢复到较早备份造成的数据丢失仍由数据库备份与恢复策略处理；应用不会补回数据库已经丢失的事务。

```mermaid
sequenceDiagram
    participant A as 写入实例
    participant D as 共享数据库
    participant B as 查询实例
    A->>D: 获取租约和递增令牌
    A->>D: 加载最新一致基线
    A->>A: 校验和构图，定时续约
    A->>D: 事务内校验令牌、租约、基线
    A->>D: 保存业务数据、版本和提交标记
    D-->>A: COMMIT
    A->>A: 原子发布本地快照
    B->>D: 定时检查版本并一致加载
    B->>B: 构图完成后替换快照
```

默认写租约 120 秒，构图期间每三分之一租期续约。写事务锁住协调行，过期令牌和过期基线均拒绝写入。租约使用数据库时间，避免两个容器的系统时钟差异决定所有权。GaussDB 的 `clock_timestamp()` 与 `EXTRACT(EPOCH FROM ...)` 用法可参见[官方时间函数文档](https://support.huaweicloud.com/intl/en-us/centralized-ref-v10-gaussdb/gaussdb-38-0047.html)。

PostgreSQL/GaussDB 快照加载使用 repeatable read；文档、payload、配置版本在同一读事务内取得。只有中文名变化时复用原图；只有湖表映射变化时只重建映射视图。文档变化仍需完整构图，内存规模仍与全量数据有关。

任务完成记录与业务数据的提交不依赖进程退出时执行 `finally`。任务接管前检查提交标记；查询标记暂时失败时保留 reconciling 和原输入，不能直接判为失败后重导。未变化任务记录 marker，但不重写图、不增加业务 revision。

## 3 共享文件与任务

两个实例必须挂载同一个可读写文件系统，并配置相同的 `LINEAGE_UPLOAD_DIR`。数据库持久化的是受校验的相对路径、文件大小、SHA-256 和所有权；不把容器宿主路径作为跨实例定位依据。

共享目录中的 `.lineage-storage-id` 与数据库记录绑定。挂错目录会拒绝启动。初始化时由一个 bootstrap 进程创建标记，两个业务实例随后校验。目录丢失时不能随意生成标记来跳过校验，应恢复同一文件存储及其标记。

上传先持久化占用令牌，再写唯一临时文件，校验完成后发布唯一文件引用。过期上传重新接管后，旧令牌不能覆盖文件。取消、过期和成功清理先持久化终态，再删除文件；失败清理稍后重试。仍被活动任务使用的文件必须保留。共享目录需要支持应用所用的文件创建和移动语义，并在实际挂载系统上检查权限。

上传提交使用确定的任务 ID，同一次提交重试返回同一任务。校验与正式导入是不同阶段。任务存活判断默认 120 秒，恢复扫描每秒执行；异常恢复不是立即无等待。会话默认保留 1 小时，任务历史默认保留最近 20 项（活动会话关联记录保留到会话释放）；过期后查询可能返回 404，不能把历史查询当永久审计。

## 4 页面与探针

响应头为 `X-Lineage-Epoch`、`X-Lineage-Revision`、`X-Lineage-Publication`。查询可传 `X-Lineage-Epoch` 和 `X-Lineage-Min-Revision`，未达到要求返回 HTTP 409 和 `code=SNAPSHOT_REFRESHING`。页面最多等待 120 秒，每次请求有 30 秒超时，只重试读取，不自动重放写请求。任务查询不受图刷新等待阻塞；任务结果本身携带已提交版本。代理必须转发这些请求及响应头，禁止缓存 API 响应。

| 接口 | 用途 |
| --- | --- |
| `/api/live` | 进程存活检查，不访问数据库；用于 Docker HEALTHCHECK |
| `/api/ready` | 本地快照与最近观测版本相同、刷新无错误，且成功检查未超过有效期时 200，否则 503；只读内存状态，不在探测请求内访问数据库 |
| `/api/health` | 构建标识、schema、配置版本、loaded/observed、刷新错误及最后检查时间 |

就绪状态以后台最近一次成功探测为准，默认约 30 秒检查一次，检查结果有效期为 90 秒。P17 使用单调时钟计算经过时间，达到有效期即退出就绪；刷新失败或版本不同也返回 503，成功检查并收敛后恢复 200。后台刷新卡住、长时间构图或写操作占用刷新锁时，旧检查结果也会过期，不能持续报就绪。响应保留 `last_checked_at`、`stale`、`refresh_error`，增加 `check_age_millis`、`max_check_age_millis`、`check_expired`、`ready`、`readiness_reason`；原因分别为 `check_expired`、`refresh_failed`、`version_mismatch` 或 `ready`。旧快照仍保留，存活检查保持 200。就绪并不承诺每个请求立即读到全局最新；写后读仍使用最低版本协议。Docker unhealthy 不自动等于负载均衡摘流或容器重启，需配置实际入口。[Docker HEALTHCHECK](https://docs.docker.com/reference/dockerfile/#healthcheck)、[重启策略](https://docs.docker.com/engine/containers/start-containers-automatically/)

## 5 发布、迁移和回滚

1. 停止 schema 7/8 的旧 Java 服务及写入入口，等待既有任务结束。不能让旧服务在 schema 9 中继续写入。
2. 一致备份 Java 数据库、共享文件和旧 JAR，记录文档清单、配置版本及计数。Python V6 数据库不能作为 Java 数据库打开。
3. 使用新 JAR 运行一次 bootstrap，允许建表和升级。已有 Java schema 7/8 自动升级为 9；生产迁移账号需具备相应 DDL 权限。
4. 验证退出码、schema=9、文档及配置未丢失、共享目录标记正确；两个业务实例使用相同新镜像，`LINEAGE_INITIALIZE_SCHEMA=false`，只校验版本。
5. 等待两个实例 ready，核对 build、配置版本及 publication，接入负载均衡，验证一次跨实例上传及查询。
6. 回滚到旧 schema 8 程序时，先停全部新实例，再恢复配套数据库与文件备份，最后启动旧 JAR。不得只回滚 JAR 而让旧程序写新 schema；备份之后的新增数据需要事先导出或选择修复前进。

单次初始化命令：

```powershell
java -jar lineage-bank.jar --spring.main.web-application-type=none --lineage.bootstrap-only=true --lineage.database.initialize-schema=true
```

bootstrap 也会加载和构建完整图，需要同样考虑启动内存；它不是常驻第三个服务。

Docker 模板在 [deploy](../deploy/compose.yaml)，镜像从项目根目录构建：

```sh
docker build -f deploy/Dockerfile --build-arg JAVA_BUILD_IMAGE="$APPROVED_JDK17_IMAGE" --build-arg JAVA_RUNTIME_IMAGE="$APPROVED_JRE17_IMAGE" -t "$LINEAGE_IMAGE" .
docker compose --env-file /secure/lineage.env -f deploy/compose.yaml run --rm --no-deps -e LINEAGE_INITIALIZE_SCHEMA=true lineage-a --spring.main.web-application-type=none --lineage.bootstrap-only=true
docker compose --env-file /secure/lineage.env -f deploy/compose.yaml up -d
```

先执行 Maven 构建生成 JAR。镜像需为经过批准的 Linux Java 17 JDK/JRE，运行用户固定 UID/GID 10001，宿主挂载目录预先授权。复制 `.env.example` 到受保护的外部配置文件再填写，不提交真实密码。两个宿主机部署时分别启动选定服务，并确认两边挂载的是同一存储；单宿主机两个容器只能验证实例能力，不能抵御宿主机故障。模板默认仅监听宿主机回环地址，按实际代理网络配置。

生产后端固定 `gaussdb`。模板的数据库入口、镜像、JVM 参数和容器内存为必填项，不提供未经压测的生产默认值。当前项目使用 PostgreSQL JDBC 驱动；具体 GaussDB 产品版本与驱动组合仍需普通连接、空库初始化和读写兼容验证，不包含主备切换演练。

## 6 内存和连接配置

每个实例各自持有全量图，启动刷新及写入期间仍有新旧快照重叠。两实例内存不能按一个实例的数值平分。第一阶段在当前 1556 份文档的隔离副本上，4 GiB 最大堆通过指定写入与并发查询场景，进程 RSS 峰值约 4.38 GiB；这是本机 SQLite 组件测试，不能等同生产容器最低规格。

建议以 `-Xms512m` 或 `-Xms1g` 作为压测起点，再据堆峰值、GC、进程 RSS、容器限额和查询时延决定 Xmx。`-Xms2g -Xmx8g` 不是必需配置；Xmx 也不是进程全部内存，容器必须为元空间、线程栈、直接内存和运行时等留余量。[Java 17 参数说明](https://docs.oracle.com/en/java/javase/17/docs/specs/man/java.html)、[Docker 内存限制](https://docs.docker.com/engine/containers/resource_constraints/)

| 环境变量 | 默认值 | 含义 |
| --- | --- | --- |
| `LINEAGE_DB_POOL_MAX_ACTIVE` | 8 | 每实例连接上限，数据库需按两个实例及迁移连接合计 |
| `LINEAGE_DB_POOL_MAX_WAIT_MILLIS` | 5000 | 连接池等待时间 |
| `LINEAGE_DB_VALIDATION_TIMEOUT_SECONDS` | 3 | 连接有效性检查超时 |
| `LINEAGE_DB_CONNECT_TIMEOUT_SECONDS` | 10 | 建连超时 |
| `LINEAGE_DB_SOCKET_TIMEOUT_SECONDS` | 0 | 驱动 socket 读取超时，0 表示关闭；应结合最长正常写事务与网络检测策略配置 |
| `LINEAGE_CLUSTER_REFRESH_INTERVAL_MILLIS` | 30000 | 版本探测间隔，构图本身另计 |
| `LINEAGE_CLUSTER_READINESS_MAX_AGE_MILLIS` | 90000 | 成功检查有效期，允许 1000–3600000 毫秒；应覆盖正常检查间隔与协调耗时 |
| `LINEAGE_COORDINATION_QUERY_TIMEOUT_SECONDS` | 5 | 短协调 SQL 的单条语句超时，允许 1–60 秒；保留更严格的既有语句限制 |
| `LINEAGE_COORDINATION_NETWORK_TIMEOUT_MILLIS` | 10000 | 借用协调连接期间的网络等待限制，允许 1000–120000 毫秒；使用后恢复，保留宿主更严格的限制 |
| `LINEAGE_COORDINATION_ACQUIRE_TIMEOUT_MILLIS` | 5000 | Druid 协调连接单次借用等待上限，允许 1–120000 毫秒；取本值与已有正数 maxWait 中较小者，不改宿主全局配置 |
| `LINEAGE_WRITE_LEASE_MILLIS` | 120000 | 写租约；需大于正常暂停/续约抖动 |

socket timeout 不是整个导入任务的时间限制，过短会中断正常全量写入。连接失败按任务状态核对和恢复，不无限阻塞 HTTP 请求。[PostgreSQL JDBC 连接参数](https://jdbc.postgresql.org/documentation/use/)

P17 的短操作限制覆盖 schema/发布版本读取、写租约申请/续期/释放、无变化发布记录、提交结果核对，以及共享任务/上传状态的读写和过期查询。全量文档加载和批量写入不套用整个协调连接的短网络时限，内部版本/锁等短 SQL 仍有语句限制。上述值分别限制单次借用、单条语句或网络等待，不能解释为整个导入任务或含多条 SQL 的事务必须在 5 秒内完成。

协调连接在执行完毕后恢复原网络超时，再归还连接池；恢复失败时丢弃连接，不能让短时限污染后续正常请求。不支持所需 JDBC 网络超时能力的驱动会报错，不静默回退为无限等待。Druid 使用每次借用的等待参数；其他类型或被包装而无法识别的宿主连接池，仍须在宿主配置有限获取等待和连接验证/建连超时。当前正式宿主共享池和商业 GaussDBV5 驱动的联合确认继续属于后期迁移范围。

## 7 验证与边界

应用单元/集成测试覆盖事务回滚、令牌过期、基线冲突、一致加载、快照刷新、提交确认丢失、核对阶段数据库不可用、任务接管、上传所有权及无变化任务恢复。页面测试见 `node tools/check-consistency.cjs` 和 `node tools/check-import-progress.cjs`。

独立进程验证工具：

```powershell
python tools/check-cluster.py --jar lineage-start/target/lineage-start-1.0.0-SNAPSHOT.jar
python tools/check-business-parity.py --offline-reference --reference-cache var/business-parity-upgrade-20261025-214121/parity
```

前者只使用新建的隔离 SQLite 和共享目录，用两个小数据 JVM 验证协议及进程终止接管，不能证明双实例全量容器容量。后者使用已保存的 Python V6 基准核对全部原始 JSON 与业务标签路径，不会访问或修改 Python 服务；基准时间之后 Python 自身的新变更不在比较范围。具体执行结果和证据目录在验收记录中补齐。

下方 2026-10-26 记录对应当时环境。之后已接入本地虚拟机的 openGauss 6.0.0，并完成独立应用功能验证；最新版本与范围以[统一执行计划](JAVA_REQUIREMENTS_EXECUTION_PLAN.md)为准。真实主备切换演练仍明确排除，部署实施不属于当前工作；双活、故障接管和全量容量验证继续暂缓。

### 2026-10-26 验收记录

最终构建 `mvn -o install` 通过，124 项测试全部通过，无失败、无跳过；现有业务模块的方法覆盖率检查通过。补充测试包括旧上传不能覆盖新上传，以及扫描期间另一实例使会话过期时不影响无关请求。前端脚本语法、版本一致性和进度恢复检查通过。Docker Compose 仅验证 YAML 结构，Java 探针已按 Java 17 编译，不代表镜像已运行。

最终 JAR SHA-256：`5da8b40da757dba51639ae83a77689218062fed431c8ebe9147c212830b0eada`。

两个独立 JVM 的最终包验证通过，证据目录：`var/cluster-rehearsal-p7mcg1jl/`。使用独立 SQLite、共享目录，每个 JVM 最大堆 1 GiB，包含跨实例上传/预览/提交/查询、重复提交返回同一任务、旧基线写入保留两边变更、跨实例发布配置、杀掉 A 后 B 接管、重启收敛及未来版本读取拒绝。接管测试仅在隔离库中提前任务时间戳，避免等待真实 120 秒超时；没有注入生产库，也没有模拟 GaussDB 主备切换。数据库完整性正常。

升级备份和固定发布包位于 `var/ha-upgrade-20261026-103005/`，`before.sqlite3` 为 Java schema 8 备份。备份时业务清单 SHA-256 为 `25978c179678d4aac62f615f0abb37f1d54f1afb6b9a89b2de2e01e76b7c4356`，文档 1556、原始/标准化 payload 3112、实体 79866、派生关系 81033、关系记录 164862、问题记录 105313、导入批次 6；中文名 3870、映射 1320、配置版本 1。

全量内存组件测试 `var/memory-write-ha-final4g-xusry56w/` 通过：最大堆 4 GiB、进程 RSS 峰值 4.39 GiB、采样堆峰值 3.99 GiB、并发查询 2892 次，约 544 秒完成冷启动、单文件更新/还原、写入中注入失败并回滚、删除/补回、全量未变化重导、清空后全量重导。原库清单与计数未变。堆接近上限，因此 4 GiB 只是该场景通过值，不能当作留足余量的生产规格；未测两倍有效数据、满量双 JVM 同时刷新或容器 P95/P99。

该内存测试使用 `149b34a6…e8a48` 构建；最终会话清理修复后逐类比对，变化仅限 `UploadSessions` 及嵌套类，受测的 Store、图、解析缓存和 Repository 字节码完全相同。比对在 `artifact.json`；最终 `5da8b40d…eada` 包已另行通过全部 Java 测试和双进程 HTTP 验证。

本机 8770 已启动最终包，PID 30688，参数 `-Xms512m -Xmx4g`，`initialize-schema=false`。单次 bootstrap 已完成原库 8 → 9 升级，随后业务进程启动正常，live/ready 均 200、loaded 与 observed 相同、无刷新错误。迁移后上述业务清单摘要和全部计数保持不变，中文名和湖表映射数量不变，数据库完整性检查为 `ok`。部署参数、日志和结果保存在同一升级目录。

最终包在本机 HTTP 服务上完成全量冻结基准比对：1556 份原始 JSON 全部一致，1520 张有目标定义的表、38550 条业务标签路径，与已接受的 Python V6 基准相比无新增差异。保留唯一已知差异：Python 把 `'' AS Biz_Label /*业务标签*/` 当作标签，Java 将其识别为空值。YBT `T_EAST_YBT_BHYXYZB::HTBH` 的 5 个中文业务、条件、来源依据及 raw/mapped 查询也验证通过。证据见 `parity/`、`business-labels.json` 和 `final-verification.json`；全程没有启动或修改 Python 服务。最终页面资源和 Java liveness 探针检查通过。
