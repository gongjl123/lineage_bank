# 按 val-app 版本对齐血缘依赖

2026-10-31 更新：当前已改为直接使用 `com.icbc.val` 公共类并增量合入现有模块，迁移步骤以[逐文件迁移说明](VAL_APP_MODEL_MIGRATION.md)为准。以下版本核对及日志兼容记录保留为历史依据；不再使用独立嵌入模块、响应转换适配器或旧 Maven profile 迁入方案。依赖按增量包内的模块清单合并，实际版本仍以内网工程有效依赖为准。

日期：2026-10-27。用户要求相同依赖优先参考 val-app 版本。本轮调整独立 `lineage-bank` 并验证兼容性，真实 `val-app` 保持只读。部署实施、数据库主备切换和暂缓的全量双实例写入/刷新测试不在本轮范围。

后续补充：已根据用户提供的内网可用版本，将 JSON Schema 校验器从 1.0.76 调整为 **2.0.0**，并核实宿主已引用指定的 **GaussDBV5** 驱动。最新变更和验证见本文末尾；前一阶段的包摘要与 170 项测试记录保留为历史证据。

基线确认：用户随后明确内网采用 **Spring Boot 3.2.3、Log4j2 2.17.1**，与参考工程根 POM 第 19、21 行的声明一致。后续分析以 `F:\大模型\项目\工商银行\project\val-app\val-app` 这份完整工程为准，不再将这两个版本列为未知。完整传递依赖树的缺失只影响尚未在本地明确的具体组件和桥接版本。

执行更新：日志依赖隔离已完成，174 项回归通过；本地公开制品的 Boot 3.2.3 + Log4j API/Core 2.17.1 组合已复现启动不兼容，**2.17.1 正式日志切换尚未完成**。另行准备的 Log4j2 2.19.0 包只是显式启用的本地验证候选，未改变默认日志后端，也不代表内网版本已获确认或已升级。详见本文末尾的执行记录。

用户后续提供的日志版本图片：图片中的分析说明指出 `log4j.version=2.17.1` 可能未参与实际版本管理，并列出 Log4j API/Core/旧 SLF4J 桥接包为 2.21.1、SLF4J API 为 2.0.9。这是一条新的版本线索，尚不是部署包 JAR 清单、有效依赖树或实际类加载来源，因此将 **2.17.1 是否为运行时版本重新列为待核实**，不能根据属性声明继续认定它已经生效，也不能据图片直接认定 CTP 的有效版本。

已只读核对本地公开版 Boot 3.2.3 BOM 与 [Spring 官方依赖表](https://docs.spring.io/spring-boot/docs/3.2.3/reference/html/dependency-versions.html)：Log4j 默认 2.21.1，**SLF4J 默认 2.0.12**，图片所写的 2.0.9 不是该版 Boot 的默认值；内网若确为 2.0.9，应继续追溯其覆盖来源。公开版 `spring-boot-starter-log4j2:3.2.3` 使用 `log4j-slf4j2-impl:2.21.1`。`log4j-slf4j-impl` 与 `log4j-slf4j2-impl` 是不同制品，前者用于 SLF4J 1.x，后者用于 SLF4J 2.x，不能只按相同版本号视为等价；参见 [Apache 日志接入说明](https://logging.apache.org/log4j/2.x/manual/installation.html)。本地参考宿主同时存在旧桥接直接声明与新桥接 starter 的引入路径，实际保留哪些包仍待有效依赖树或部署包清单确认。

后续按内网有效依赖复用宿主后端。若确认宿主已采用匹配的 Log4j 2.21.1 与 SLF4J 2.x 桥接，则据此制定正式接入方案，不沿用用于排查的 2.19.0 候选版本。本次仅补充分析记录，未改依赖或启动验证；应用双活相关验证按用户要求留到 Java 需求完善之后。

### 根 POM 日志排除项与各模块引入路径复核

用户指出根 POM 已排除 `org.apache.logging.log4j:log4j-to-slf4j`。重新解析参考工程全部 8 份 POM 后确认该声明存在，前面的说明没有完整展开它的作用范围及其他引入路径，应按下表理解。

| 文件及位置 | 源码事实 | 影响 |
| --- | --- | --- |
| 根 `pom.xml:269`，排除项在第 283—286 行 | `dependencyManagement` 中管理 `spring-boot-starter-validation:3.5.7`，排除 `log4j-to-slf4j`、`logback-classic`、`spring-boot-starter` 等 | `val-domain` 对 validation starter 的引用继承该管理。它阻断此依赖路径的默认日志引入；不是整个项目对这几个包的全局禁用规则，也不指定 Log4j/SLF4J 的版本。该路径同时排除了 starter 本身。 |
| `val-app/pom.xml:70`、`:92` | web starter、PageHelper starter 分别排除 `spring-boot-starter-logging` | 对各自依赖路径排除默认日志组件，体现了复用 Log4j2 后端的接入意图。 |
| `val-app/pom.xml:48` | Log4j2 starter 的排除列表包含 `log4j-slf4j-impl`、`jul-to-slf4j`、`log4j-jul`、`log4j-core` | 未排除名字带 `2` 的 `log4j-slf4j2-impl`。公开版 Boot 3.2.3 的这个 starter 依赖的正是带 `2` 的制品，不能用旧桥接的排除项推断新桥接也已排除。实际 starter 版本仍以 CTP 有效管理为准。 |
| `val-app/pom.xml:106`、`val-common/pom.xml:25`、`val-start/pom.xml:52` | 三个模块均直接声明 `log4j-api`、`log4j-core`、`log4j-slf4j-impl`，没有就地指定版本 | starter 路径上的 Core/旧桥接排除项不会消除这些直接依赖。相同坐标通常由 Maven 仲裁为一个版本，不能因多模块声明就认定部署包重复；新旧桥接则属于两个不同坐标。 |
| `val-app/pom.xml:44` | AOP starter 的本地声明没有显式排除默认日志 | 这是另一条需核查有效依赖的路径。若采用公开版 starter 的默认传递关系，可能经 starter 引入默认日志；CTP 管理可能影响结果，因此这里只记录待核查路径，不宣称部署包已经存在冲突。 |
| 根 `pom.xml:19`、`:21`、`:83` | 声明 Boot 3.2.3、`log4j.version=2.17.1`，实际导入的是 `ctp7-dependencies`；本地根 POM 未直接导入 Boot BOM，也未直接管理 Log4j 三个组件的版本 | Boot 公开默认值只能作对照，不能替代缺失的 CTP 有效管理结果；排除某个桥接也无法证明具体版本已经切换。 |

三个名字相近的组件方向不同：`log4j-to-slf4j` 是 **Log4j API → SLF4J**；`log4j-slf4j-impl` 是 **SLF4J 1.x → Log4j2**；`log4j-slf4j2-impl` 是 **SLF4J 2.x → Log4j2**。排除前者符合使用 Log4j2 后端的方向，但不解决后两者的版本匹配问题。Maven 的排除按依赖路径生效，参见 [Maven 官方说明](https://maven.apache.org/guides/introduction/introduction-to-optional-and-excludes-dependencies.html)；组件方向参见 [Apache 官方说明](https://logging.apache.org/log4j/2.x/manual/installation.html)。

当前可由本地源码确定的是：宿主已经显式配置多条默认日志排除路径并接入 Log4j2，血缘嵌入模块应继续复用宿主后端。尚不能确定的是 CTP 仲裁后的实际版本及最终是否保留新旧桥接、其他默认日志路径。本次只补充 POM 分析和文档，不修改内网工程、不切换版本或执行运行验证。

## 版本原则与影响范围

先区分宿主 POM 中明确声明的制品版本、BOM 管理的实际传递版本和仅为属性但未必生效的数值。对已确认的同一制品优先沿用宿主版本；涉及 Jackson 等配套库时用 BOM 管理完整兼容组合，避免仅替换一个子模块。不能把 `spring-boot-starter-validation` 的版本号当成整套 Boot 已经升级。

修改宿主父 POM 的公共依赖会影响所有引用模块、接口序列化、文件处理、参数校验和测试工具。本轮先在血缘验证，并不据此宣布真实内网工程无影响；宿主完整依赖树、内网 CTP BOM 和原有业务回归仍是后期合入依据。

## 本轮候选

| 依赖 | 原血缘 | val-app 明确声明 | 调整方式 |
| --- | --- | --- | --- |
| Jackson 时间模块 | 2.15.4 | 2.21.5 | 导入 Jackson BOM 2.21.5，连同核心与其他模块一起核对，不单换时间模块 |
| Commons IO | 2.15.0 | 2.14.0 | 父 POM 显式管理 2.14.0，验证 POI 文件读取及相关接口 |
| Validation starter | 3.2.3 | 3.5.7 | 制品版本对齐 3.5.7，保留 Boot 3.2.3 基线并核对实际 provider/EL/Boot 版本 |
| Druid / POI | 1.2.16 / 5.2.5 | 1.2.16 / 5.2.5 | 已一致，保留 |
| JUnit / Mockito / JaCoCo | 4.13.2 / 2.23.0 / 0.8.8 | 相同 | 已一致，保留 |
| Byte Buddy | 血缘解析为 1.14.12 | 部分宿主 POM 显式 1.9.3 | core 对齐 1.9.3，Java 17 命名包探针和完整回归通过；agent 未获宿主明确版本，保持 BOM 管理的 1.14.12 |
| Hamcrest | 2.2 | 显式 hamcrest-core 1.3 | core/library 配套为 1.3，排除测试 starter 带入的 2.x 单体包，避免重复类 |

val-app 仍同时出现 `javax.validation` 和 `jakarta.validation`，两种包名不能互换；本轮血缘继续使用 Boot 3 对应的 Jakarta 校验。宿主 CTP 私有 BOM 当前本地缺失，Spring、日志及其他传递版本不能凭属性值猜测。

## 执行记录

- [x] 保存变更前 POM、源码摘要与只读宿主摘要。
- [x] 核对目标公共制品可获取；Jackson 时间模块 2.21.5、Validation starter 3.5.7 均可从 Maven Central 获取。
- [x] 核对候选实际依赖树及测试工具兼容性。
- [x] 全模块构建与行为回归。
- [x] 对实际 openGauss 数据进行单 JVM 只读内容核对。
- [x] 记录最终采用版本、例外、宿主影响和证据。

使用本轮独立 Maven settings 下载公共依赖，不修改用户 Maven settings 或参考工程。证据放在 `var/dependency-alignment-20261027`。

参考：[Maven 依赖管理规则](https://maven.apache.org/guides/introduction/introduction-to-dependency-mechanism.html)、[Jackson BOM](https://github.com/FasterXML/jackson-bom)。

## 实际采用的组合

父 POM 中显式管理共享版本，并把 Jackson BOM 放在 Boot BOM 之前。不是只增加 properties，而是以实际依赖树确认生效。

| 组件 | 实际解析版本 | 说明 |
| --- | --- | --- |
| Jackson core/databind、jdk8/jsr310、parameter-names | 2.21.5 | 以宿主明确的时间模块版本为锚点，按 BOM 配套 |
| Jackson annotations | 2.21 | BOM 指定的合法组合，不强行套用 2.21.5 |
| Commons IO | 2.14.0 | 与宿主明确声明一致 |
| Validation starter | 3.5.7 | 与宿主明确声明一致 |
| Boot / Spring | 3.2.3 / 6.1.4 | 保留原基线，没有整体升级到 Boot 3.5.7 |
| Hibernate Validator / Tomcat EL | 8.0.1.Final / 10.1.19 | 由现有 Boot BOM 管理，不等于 starter 上游默认的 8.0.3.Final / 10.1.48 |
| Byte Buddy core / agent | 1.9.3 / 1.14.12 | 仅测试；core 按宿主，agent 的宿主实际版本待 CTP 有效依赖树确认 |
| Hamcrest core/library | 1.3 | 仅测试；移除 2.x 单体包和未使用的 Mockito 5 Jupiter 适配，保留 Mockito 2/JUnit 4 组合 |

Druid 1.2.16、POI 5.2.5、JUnit 4.13.2、Mockito 2.23.0、JaCoCo 0.8.8 已相同，保持。独立启动的驱动、宿主日志实现、数据源、上传限额及数据库结构没有因本轮版本对齐而调整。

Byte Buddy 的最初无包名示例出现包定义错误，不能用它判定项目所有 Java 17 测试不兼容。改为与本工程一致的命名包后，旧/新版本及有/无宿主 add-opens 的四组对照通过；最终采用的旧版还通过了本工程完整回归。这是当前项目的验证范围，不构成对任意新增测试用法的保证。

## 验证结果

- 全模块构建及原覆盖率门禁通过，**170 项测试，0 失败、0 异常、0 跳过**。
- 迁移模板使用真实 val-app 的六个 common 源文件，实际 `PlainResult`、模块开关、共享池、路径隔离、MVC 及两个过滤器的响应均通过。
- 初次全量只读预检可用内存约 4.89 GiB，不到 5 GiB，未启动 JVM；后续资源回升到约 5.26 GiB 后完成单 JVM 核对。实际 openGauss 中 **1,556 份文档、8 组完整图摘要**与既有基准一致，Python 12 张表前后内容摘要一致，Java 业务版本未变。
- 单 JVM 只读 RSS 采样峰值约 2.34 GiB，主机可用内存最低约 3.09 GiB。它不是写入峰值或双实例容量结论，也不与历史不同负载计算内存改善比例。
- 参考 val-app 源码和 POM 保持只读，现有 Java 源码未改动。本轮只修改血缘父 POM 的依赖管理并增加核对工具及文档。

本轮包 SHA-256：`609c1380c2307ea344adf606715c007749132364dfbec884d245980dad13e684`。完整核对见[verification.json](../var/dependency-alignment-20261027/verification.json)，全量只读结果见[实际数据核对](../var/cluster-rehearsal-dependency-readonly-8_97ask9/result.json)。源码和包分别保留在本轮证据目录、`var/verification-artifacts`。

本机验证公共版本时使用 `var/dependency-alignment-20261027/settings-public.xml`，不覆盖用户 Maven settings。首次离线生成依赖树因公共镜像来源缓存未建立而停止，随后在线补齐公共插件后成功；这不是应用代码兼容性失败。正式内网构建仍需使用批准的仓库并同步上述版本。

## 如果调整真实 val-app 的公共版本

血缘回归通过不能等同于整个 val-app 无影响。宿主当前只明确管理了部分 Jackson 子模块，例如时间模块 2.21.5 和若干 JAX-RS/JAXB 模块 2.9.9；其他组件可能来自 CTP BOM。正式合入前先取得有效依赖树，再决定由宿主父 POM 管理的配套版本，不能直接将血缘 BOM 无条件覆盖到宿主。

| 调整项 | 可能受影响的现有业务 | 合入前应核对 |
| --- | --- | --- |
| Jackson 家族 | 所有 JSON 接口、日期时间、枚举、空值、报告数据及第三方客户端 | 公共返回体与 DTO 序列化、反序列化，以及旧 JAX-RS/JAXB 依赖的配套关系 |
| Commons IO / POI 传递依赖 | Excel 导入导出、报表及文件处理 | 宿主已有 Excel 和文件用例，防止缺方法或行为差异 |
| Validation / provider | 参数校验和统一异常返回 | 实际 provider 版本、javax/Jakarta 混用、注解生效与错误状态 |
| 测试工具 | 原有 Mockito/PowerMock、JUnit 用例及覆盖率 | 内网测试矩阵和重复类；血缘未使用的 PowerMock 不随意改动 |
| Spring / SLF4J / Log4j2 | 全局上下文、日志、调度及框架扩展 | CTP 有效依赖树；不能把未确认生效的属性值当作真实版本直接复制 |

当前结论是“已确认的共享版本优先按宿主对齐，血缘已完成上述范围回归”。真实宿主整体构建和原有业务回归尚未执行；数据库主备切换及全量双实例写入/刷新仍按既有范围排除或暂缓。

## 内网可用校验器版本及现有 GaussDBV5 引用

用户补充内网仓库有 `com.networknt:json-schema-validator` 的 1.0.69、2.0.0、3.0.0。血缘的标准、旧格式两份 Schema 都声明 Draft 2020-12，并使用 `$defs` 引用，不能仅按版本接近程度降级。

| 候选版本 | 与当前项目的关系 | 结论 |
| --- | --- | --- |
| 1.0.69 | 该版本源码的 `SpecVersion.VersionFlag` 只有 V4、V6、V7、V201909；官方变更记录显示 1.0.71 才增加 Draft 2020-12 支持 | 不采用；不改写 Schema 来迁就旧校验器 |
| 2.0.0 | 支持 Draft 2020-12，使用 Jackson 2；相对 1.x 重命名 API，错误集合由 Set 改成 List | 已采用，并完成接口适配与回归 |
| 3.0.0 | 改为 Jackson 3，要求 Java 17 | 当前工程仍采用 Jackson 2，不引入另一套 Jackson 大版本 |

依据：[官方升级说明](https://github.com/networknt/json-schema-validator/blob/master/doc/upgrading.md)、[2.0.0 迁移说明](https://github.com/networknt/json-schema-validator/blob/master/doc/migration-2.0.0.md)、[官方变更记录](https://github.com/networknt/json-schema-validator/blob/master/CHANGELOG.md)。同时下载并校验 Maven Central 的 1.0.69 源码制品，保存其枚举检查结果，避免只依据当前分支 API 推断旧版本能力。

`LineageSchemaValidator` 改用 2.0.0 的 `SchemaRegistry`、`Schema`、`SpecificationVersion` 和 `Error`。显式保留 LEGACY 字段路径，例如 `$.derivations[0].sources[0].ref`，继续返回血缘自己的 `SCHEMA_ERROR`、文档名和 ERROR 严重级别，按路径和消息排序，最多 50 条、每条消息最多 600 字符。新版本的消息不再自带字段位置，因此适配层重新添加路径前缀；校验库的具体错误措辞可能变化，不把英文措辞作为接口契约。没有放宽 Schema、增加在线外部资源下载配置或改动血缘图计算。

实际依赖树为校验器 **2.0.0**、Jackson core/databind/YAML **2.21.5**、annotations **2.21**、`com.ethlo.time:itu` **1.14.0**。Jackson 仍由前一阶段的 BOM 配套管理，未引入 `tools.jackson` 的 Jackson 3 类库。正式内网构建还需确认这些传递制品也可从批准的仓库解析。

### 数据库驱动是宿主已有依赖

已只读核对真实内网工程：

- 根 `pom.xml` 的 `dependencyManagement` 已管理 `org.postgresql.Driver:GaussDBV5:505.2.1.SPC0600_26.2.2`。
- `val-app/pom.xml` 的 `dependencies` 已引用同一 groupId/artifactId，版本继承根 POM。
- 因此后期迁入时直接复用该依赖和宿主 DataSource，不另加驱动，不将血缘独立启动模块的 `org.postgresql:postgresql` 带入宿主。迁移 profile 的注释已写明这一点。

两个 Maven 坐标不是同一制品。此前独立包对本地 openGauss 6.0.0 的测试使用 PostgreSQL 兼容驱动，不能据此称指定 GaussDBV5 已完成实测。本机 Maven 缓存和参考工程中未找到该 GaussDBV5 版本的 JAR，本轮没有执行该驱动的运行验证，也没有修改内网 POM、切换驱动或触碰运行中的数据库。

### 本次补充的验证结果

- 全模块构建及既有覆盖率门禁通过：**174 项测试，0 失败、0 异常、0 跳过**。新增 4 项用例覆盖嵌套 `$defs` 引用、两类 source、额外字段拒绝、错误路径、稳定排序、数量及消息长度上限。
- 对保留的 Java SQLite 数据库以只读方式逐份读取 **1,556 份原始 JSON**，分别使用前一阶段 1.0.76 包和新 2.0.0 包重新校验、标准化及生成语义问题。两边全部通过，标准化文档与语义问题的逐文档摘要完全一致；原数据库文件摘要未变。每次只启动一个 512 MiB 堆的验证 JVM，均已退出。这是原始内容兼容性验证，不是本轮运行中 openGauss 的图查询验收。
- 真实宿主六个 common 源文件参与的隔离模板检查通过：实际 `PlainResult`、模块开关、共享池、MVC、过滤器返回及路径隔离保持兼容。
- 内网参考工程 **1,273 个源码/POM 文件保持不变**。原运行包未替换，原端口和服务未操作；数据库主备切换、暂缓的全量双实例写入/刷新未执行。

最新包 SHA-256：`1ae7a735b6532a66fede11a451820e4d30b1f583bbec39c3c175efcaf7f9ad5f`。证据见 [verification.json](../var/intranet-dependency-selection-20261027/verification.json)、[原始内容对照](../var/intranet-dependency-selection-20261027/schema-compatibility-final/result.json)。源码快照和依赖树保存在 `var/intranet-dependency-selection-20261027`；原始对照工具第一次误将 Java SQLite 的原文按 Python zlib 格式解码而停止，原文格式核实后完成上述对照，首次停止记录保留，没有修改业务数据。

构建仍使用前一阶段的独立公共仓库 settings，完整命令为 `mvn -s var/dependency-alignment-20261027/settings-public.xml -B -ntp install`。可用 `tools/check-schema-compatibility.py` 对指定新旧包复核原始文档，用 `tools/check-intranet-dependency-selection.py` 核对本次证据。真实 val-app 的 CTP 依赖树、整体构建、原业务回归和指定 GaussDBV5 驱动实测仍属于后期合入验证。

## 后续复查：仍存在的差异与冲突核对项

本节是对当前 2.0.0 校验器版本包的只读复查，未修改业务代码、依赖版本或真实 val-app。不能把“独立血缘测试通过”写成“合入宿主后全部依赖无冲突”。

独立包 SHA-256 仍为 `1ae7a735b6532a66fede11a451820e4d30b1f583bbec39c3c175efcaf7f9ad5f`。扫描其 60 个生产依赖 JAR，按 Java 17 选择 multi-release JAR 中实际生效的类，排除模块描述符后共 24,949 个类，**未发现依赖 JAR 之间的重复类**；SLF4J 2 的服务声明只有 Logback 一种。结合此前 174 项回归，当前没有发现独立包的重复类或多日志实现问题。此扫描不等于完整二进制兼容性检查，也没有覆盖宿主合包后的类路径。

| 项目 | 当前血缘 | 宿主已知事实 | 状态与处理方向 |
| --- | --- | --- | --- |
| SLF4J / 日志绑定 | SLF4J 2.0.12；独立包用 Logback 1.4.14，Log4j API/to-SLF4J 为 2.21.1；迁移模板排除默认 logging starter | 用户已确认 Log4j2 2.17.1；val-app、val-common、val-start 直接声明 `log4j-slf4j-impl`，val-app 还引入 `spring-boot-starter-log4j2` | **后端与 Log4j API 版本确有差异，桥接链需完整分析**。不能仅凭旧绑定的声明认定宿主日志失效；starter 可能已传递 SLF4J 2 绑定。实际桥接版本仍需与宿主管理核对，见下文补充 |
| Jackson 扩展 | core/databind/YAML 2.21.5，annotations 2.21 | 根 POM 管理 JAX-RS provider/base 和 JAXB annotations 2.9.9，jsr310 2.21.5；core 的有效版本未知 | **版本管理尚未统一**。2.9.9 项目前只确认出现在 dependencyManagement，未在模块直接依赖发现引用，不能宣称已同时装入运行包。取得有效依赖树后确认是否由其他依赖传入，再按宿主配套管理，回归原有 JSON 接口 |
| 参数校验 API | Jakarta Validation 3.0.2，Hibernate Validator 8.0.1.Final | 根 POM 管理 `javax.validation:validation-api:2.0.1.Final`；业务源码中 33 个文件导入 javax.validation，20 个文件导入 jakarta.validation | **存在两套 API 用法**。包名不同，不属于重复类冲突，但旧注解不能作为 Jakarta 注解使用；需核对宿主 provider 与具体接口的校验是否生效，血缘保留 Jakarta |
| Boot / Spring / 容器与校验 provider | Boot 3.2.3、Spring 6.1.4、Tomcat 10.1.19、HV 8.0.1.Final | 用户确认 Boot 3.2.3，根 POM 声明一致；实际 import 的是私有 CTP BOM；Validation starter 明确为 3.5.7 | **Boot 版本已一致**。剩余核对仅涉及 CTP 是否覆盖 Spring、容器、校验 provider 等传递组件，不能再把 Boot 基线说成未知 |
| JDBC 驱动 | PostgreSQL 42.6.1 只在独立启动模块；embedding 不传递它 | val-app 引用 GaussDBV5 指定版本，val-common 还引用 `com.huawei.mppdb:gsjdbc200:8.2.1.1` | **独立兼容驱动已隔离；宿主双驱动仍需核对**。两份私有 JAR 本地均未找到，不能断言其 Driver 类重复或不重复；后期检查批准 JAR、最终运行类路径和 DataSource 的实际驱动，不直接删除现有业务依赖 |
| 测试依赖 | Byte Buddy core 1.9.3、agent 1.14.12；JUnit 4、Mockito 2 组合已通过回归 | core 1.9.3、JUnit 4.13.2、Mockito 2.23.0、Objenesis 2.6、Hamcrest core 1.3 已明确；agent 的有效版本未知 | **测试范围的待确认项**。core 已对齐；不能把 agent 的未知版本说成已确认不同，也不能把独立回归推广到宿主 PowerMock 全部用例 |

日志绑定依据：[Apache Log4j 官方安装说明](https://logging.apache.org/log4j/2.x/manual/installation.html#impl-core-bridge-slf4j)，其中区分了 SLF4J 1.x 的 `log4j-slf4j-impl` 和 SLF4J 2 的 `log4j-slf4j2-impl`。以上是已确认声明与有条件的合包风险，不代表已经观测到宿主运行报错。

继续保留的额外依赖包括 `json-schema-validator:2.0.0`、其传递依赖 `itu:1.14.0` / `jackson-dataformat-yaml:2.21.5`，以及独立 SQLite 存储使用的 `sqlite-jdbc:3.43.2.0`。它们未在宿主 POM 直接声明，不等于宿主传递树中必然不存在；仍需确认内网批准仓库的可用性和最终版本。额外依赖本身不是冲突。

补充确认：XMLBeans 5.2.0、Objenesis 2.6 也与宿主明确声明一致。Druid 1.2.16 在血缘承担 SQL 解析，宿主使用 Hikari 连接池不构成二者必须二选一的版本冲突；迁移仍复用宿主池。

本地缺少 `com.icbc.ctp:ctp7-dependencies:7.00.1000050.0-SNAPSHOT` 的有效 POM，因此未能完成宿主全量版本解析。只读参考工程 1,273 个源码/POM 文件摘要未变。复查证据见 [生产包类路径扫描](../var/dependency-review-20261027/standalone-classpath-scan.json) 与 [宿主 POM 声明和当前解析版本](../var/dependency-review-20261027/host-pom-declarations.json)。本次没有重跑已通过且代码未变的业务测试，没有连接或修改数据库。

## 用户确认基线后的目录与日志引用链补充

以用户再次确认的 `F:\大模型\项目\工商银行\project\val-app\val-app` 为唯一参考工程，扫描包含隐藏文件和被忽略构建目录的 2,112 个文件，核对根 POM 与七个模块 POM。现有 target 中包含复制的资源文件；未发现依赖 JAR、WAR、有效 POM 或依赖树报告。目录唯一 ZIP 是 6,862 字节的业务模板，内部没有依赖制品。目录可以分析出直接引用、明确版本、继承及 exclusions，不能由缺少的二进制制品推断最终桥接类。

可以明确的主要版本如下，后续直接作为对齐依据：

| 组件 | 内网基线 | 依据 / 血缘当前状态 |
| --- | --- | --- |
| Java / Spring Boot | 17 / 3.2.3 | 根 POM 和用户确认；血缘已一致 |
| Log4j2 | 2.17.1 | 根 POM 和用户确认；血缘独立包当前后端为 Logback，Log4j API 为 2.21.1，此项尚有差异 |
| Druid | 1.2.16 | 根 POM；血缘已一致 |
| POI / XMLBeans | 5.2.5 / 5.2.0 | 根 POM；血缘已一致 |
| Commons IO | 2.14.0 | 根 POM、val-start 显式引用；血缘已一致 |
| Jackson jsr310 | 2.21.5 | 根 POM；血缘已一致，并用 Jackson BOM 配套 |
| Validation starter | 3.5.7 | 根 POM；血缘已一致，不代表 Boot 主版本为 3.5.7 |
| JUnit / Mockito / Objenesis | 4.13.2 / 2.23.0 / 2.6 | 根 POM与模块声明；血缘已一致 |
| Byte Buddy core / Hamcrest core | 1.9.3 / 1.3 | 根 POM与模块声明；血缘已一致 |
| GaussDBV5 | 505.2.1.SPC0600_26.2.2 | 宿主根 POM 管理、val-app 模块引用；迁入复用 |

日志链还有两个具体事实需要保留：

1. `val-app/pom.xml` 第 48 行已引用 `spring-boot-starter-log4j2`，同时排除 `log4j-slf4j-impl`、`jul-to-slf4j`、`log4j-jul`、`log4j-core`。不能忽略这条 starter 引用，只凭第 115 行直接引用旧绑定就判断宿主没有 SLF4J 2 provider。
2. Maven Central 的官方 Boot 3.2.3 日志 starter 声明 `log4j-slf4j2-impl:2.21.1`、`log4j-core:2.21.1`、`log4j-jul:2.21.1`；宿主上述 exclusions 没有排除 `log4j-slf4j2-impl`。若使用标准 starter，这条新绑定依赖路径仍存在，最终版本再受宿主管理影响。这是公开制品的解析依据，不是对宿主实际已加载版本的断言。

此前“使用 SLF4J 2 对应绑定”的原则还需补上版本限制：公开的 `log4j-slf4j2-impl` 从 2.19.0 开始发布，没有 2.17.1 制品，不能简单写成 `log4j-slf4j2-impl:2.17.1`。内网已确认的 Log4j2 基线仍按 2.17.1 保留，后续围绕现有完整日志链验证血缘接入，不能未经验证把其他 Log4j 组件一并升级或降级。

公开依据：[Boot 3.2.3 日志 starter POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-log4j2/3.2.3/spring-boot-starter-log4j2-3.2.3.pom)、[SLF4J 2 绑定发布版本](https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-slf4j2-impl/maven-metadata.xml)、[Apache 2.19.0 发布说明](https://apache.googlesource.com/logging-log4j2/+/f5c60dbc310291701cff115e91d11d80bc2ed444/RELEASE-NOTES.md)。本次补充证据见 [inspection.json](../var/host-baseline-confirmation-20261027/inspection.json)。此轮完成基线确认和分析更正，业务代码、POM 和当前验证包均未改变。

## 日志对齐执行：已完成隔离，固定版本存在实际兼容阻碍

用户同意继续后，先在隔离目录中使用 Java 17、Boot 3.2.3、SLF4J 2.0.12 验证日志组合。依赖来自 Maven Central 并核对校验和，所有探针均使用自己的工作目录；未启动原服务、访问 openGauss 或执行数据库主备切换。

| Log4j API | Core | SLF4J 绑定 | 本地公开制品实测结果 |
| --- | --- | --- | --- |
| 2.17.1 | 2.17.1 | slf4j2-impl 2.21.1 | Boot 日志初始化失败，缺少 `PropertiesUtil.addPropertySource(PropertySource)` |
| 2.17.1 | 2.17.1 | slf4j2-impl 2.19.0 | 同一 Boot 初始化错误，更换绑定无法解决 |
| 2.17.1 | 2.17.1 | slf4j-impl 2.17.1 | SLF4J 2 获得 NOPLoggerFactory；旧绑定不能提供所需实现 |
| 2.21.1 | 2.17.1 | slf4j2-impl 2.21.1 | 初始化 Core 失败，缺少 `LoaderUtil.getClassLoaders()` |
| 2.19.0 | 2.17.1 | slf4j2-impl 2.19.0 | 同一 Core 初始化错误 |
| 2.19.0 | 2.19.0 | slf4j2-impl 2.19.0 | 对照验证通过，随后完成打包运行与宿主模板日志验证 |

失败日志和加载制品位置保留在 `var/logging-alignment-20261027` 各候选目录。该结果只说明所测公开制品组合不兼容，不据此断言内网正在运行的应用有故障。用户确认的内网基线仍按 Boot 3.2.3 / Log4j2 2.17.1 记录；下一步需要明确内网实际加载的 API、Core、绑定版本或 CTP 对日志初始化的适配，才能决定正式切换方案。没有通过手工改写第三方类、关闭 Boot 日志系统或忽略缺失方法来绕过问题。

### 已落入工程的独立改动

- `lineage-web/pom.xml` 在 Web 和 Validation starter 两条依赖边上排除默认 logging starter。`lineage-web`、`lineage-embedding` 的生产运行依赖树不再包含 Logback、Log4j Core、SLF4J 绑定或反向 Log4j-to-SLF4J 桥；业务代码仍使用日志 API，测试范围可保留自己的实现。
- `integration/val-app/pom-profile.xml` 额外排除血缘传递的 Log4j API，使用宿主已经直接声明的 API 版本。当时新增 `logging/lineage-loggers.xml` 片段（2026-11-08 已移除，当前直接复用宿主 `com.icbc.val` 日志配置），供后期合入宿主已有 `<Loggers>`：血缘日志复用 `async.core.appender` 和 `stdout`，`additivity=false` 防止再由 Root 重复输出。该片段不替换宿主配置，不携带新的后端。
- `lineage-start` 增加显式的 `logging-log4j2-candidate` profile。该候选把 API/Core/SLF4J 2 绑定/JUL 全部固定为 **2.19.0**，输出到独立的 `target/log4j2-candidate`。没有自动激活，也没有安装候选包覆盖默认 Maven 制品；默认构建仍使用既有 Logback 实现。
- 独立启动模块增加 `log4j2-spring.xml`，仅当选用 Log4j2 后端时生效，未进入嵌入模块。使用 UTF-8 控制台和滚动文件；默认 `var/logs/lineage.log`，单文件 20 MB、最多 7 个压缩备份。可通过 `logging.file.path`、`lineage.logging.max-file-size`、`lineage.logging.max-backups` 配置。宿主迁入继续使用自己的文件策略。

### 验证范围和交付物

- 默认全模块构建、覆盖率门禁及 **174 项测试全部通过**；默认完整应用以 bootstrap-only、私有 SQLite 启动并正常退出，可选 Log4j2 配置未被激活。
- 2.19.0 可选包通过完整应用启动/关闭、经典及 fluent 日志、MDC map/stack、UTF-8、异常堆栈、JUL 转发、实际 `Slf4jOperationLogSink`、控制台/文件单次输出及文件滚动验证。滚动探针使用 8 KB / 2 份备份，确认上限生效。
- 宿主模板使用真实六个 common 源文件和真实 `log4j2.xml` 的隔离副本，合并新增 Logger 片段，使用候选包的日志库验证。模块开关、共享池、实际 `PlainResult`、路径及过滤器响应均通过；血缘标记在 `provider.core.log` 和控制台各出现一次，未重复写入 `provider.other.log`。这是 **2.19.0 候选实现** 对宿主配置和模板的验证，不是内网 2.17.1 全工程验收。
- 既有业务 Java 源码、参考工程 1,273 个源码/POM 文件、原 SQLite 数据与原运行包均保持一致。所有本轮验证 JVM 均已退出；数据写入仅发生在独立验证目录的新建 SQLite 中。

默认新构建包 SHA-256：`d697a072b1599579cc136488ead756fa693e11550352e0e3839bffffde16a39e`。可选候选包 SHA-256：`94b652f300813375dc39944a0e172364b1eb24fefb46621604be549ec4a402cd`。两者及此前的已验证包分别归档，未替换原运行包。

汇总见 [verification.json](../var/logging-alignment-20261027/verification.json)，其中显式标记 `requested_log4j_2171_switch_completed=false`。候选包运行结果见 [logging-package-necx6dpq](../var/logging-package-necx6dpq/result.json)，宿主配置验证见 [val-bridge-9sukeafw](../var/val-bridge-9sukeafw/result.json)。源码复核包位于本轮目录的 `review-source.zip`。

复现命令（从仓库根执行）：

```text
mvn -s var/dependency-alignment-20261027/settings-public.xml -B -ntp install
mvn -s var/dependency-alignment-20261027/settings-public.xml -B -ntp -pl lineage-start -Plogging-log4j2-candidate -DskipTests package
python tools/check-logging-package.py --jar lineage-start/target/log4j2-candidate/lineage-start-1.0.0-SNAPSHOT.jar
# 历史桥接命令已退役；当前源码集成检查：
python tools/check-val-source-integration.py
```

候选打包复用默认构建已通过的模块；启动模块没有额外 JUnit 用例，其候选实际运行由后两项独立验证覆盖。正式切换前仍须解决内网版本组合的确认问题，不能把“候选通过”写成“2.17.1 对齐完成”。
