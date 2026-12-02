# 迁入 val-app 的 Maven 仓库核查清单

2026-10-31 更新：当前采用 Java 源码增量合入，迁移操作以[逐文件迁移说明](VAL_APP_MODEL_MIGRATION.md)及增量包内的模块依赖核对、依赖片段为准。以下保留历史仓库核查依据；旧 `pom-profile.xml`、独立嵌入模块及适配器方案不再作为迁入步骤，不覆盖内网 POM。

核查日期：2026-10-29。

对比当前 `lineage-bank` 全部 9 份 POM 与 `F:\大模型\项目\工商银行\project\val-app\val-app` 全部 8 份 POM，以后续代码迁入宿主、复用宿主启动入口和数据源为目标。迁入路径参考 `integration/val-app/pom-profile.xml`。本轮仅整理清单，没有修改 Java、POM 或宿主工程。

**建议优先查：校验器 2.0.0、itu 1.14.0、SQLite JDBC 3.43.2.0，以及 Jackson 配套制品。** POI、Druid 等已有相同明确版本，不应重新算成新增依赖。

注意：“宿主 POM 未声明”不等于“内网仓库没有”。本地缺少 `com.icbc.ctp:ctp7-dependencies:7.00.1000050.0-SNAPSHOT` 的 POM，因此无法取得宿主完整有效版本。下列当前解析版本来自本次对血缘工程执行的离线 Maven 查询，不能当成宿主已经采用的版本。

## 1. 优先去内网仓库查的制品

每项请查精确 groupId、artifactId、version；JAR 库同时需要对应 POM 和其父 POM/导入 BOM。只有 JAR、缺少 POM 或传递依赖，仍可能构建失败。

| 优先级 | Maven 坐标 | 相对宿主的情况 | 用途与迁移处理 |
| --- | --- | --- | --- |
| 高 | `com.networknt:json-schema-validator:2.0.0` | 宿主未显式声明；血缘新增直接依赖 | JSON Schema 校验。已有历史记录称内网存在 2.0.0，本次按当前代码确认仍用该版；需要连同传递依赖核查。不要随意换成 1.0.69 或 3.0.0，已有版本适配记录见旧对齐文档。 |
| 高 | `com.ethlo.time:itu:1.14.0` | 宿主未显式声明；校验器传递引入 | 易漏项。即使校验器本体已有，也需检查此包。 |
| 高 | `org.xerial:sqlite-jdbc:3.43.2.0` | 宿主未显式声明；血缘新增直接依赖 | 当前 `val-infrastructure` 以 compile 引入，`LineageStorageConfig` 直接 import/创建 `SQLiteDataSource`。即使生产使用 GaussDB，按现有源码迁移编译仍需此包；若内网不提供，需要先拆分 SQLite 配置与依赖，再验证。不能只删 POM 依赖。 |
| 高 | `com.fasterxml.jackson:jackson-bom:2.21.5`，类型 `pom` | 血缘显式导入；宿主本地 POM 未导入此 BOM | 血缘统一 Jackson 2 配套版本所用。若保留血缘独立父 POM，必须能解析；若改为宿主统一管理，需要先确认 CTP 有效版本再决定是否导入。 |
| 高 | `com.fasterxml.jackson.core:jackson-core:2.21.5` | 宿主已有坐标，但有效版本待 CTP 确认 | 不能仅凭宿主 jsr310 为 2.21.5 就认定 core 同版。 |
| 高 | `com.fasterxml.jackson.core:jackson-databind:2.21.5` | 宿主已有坐标，但有效版本待 CTP 确认 | 与校验器及现有接口 JSON 共用，需要核查精确版本。 |
| 高 | `com.fasterxml.jackson.core:jackson-annotations:2.21` | 宿主已有坐标，但有效版本待 CTP 确认 | 本次 BOM 解析值是 **2.21**，不要填写为 2.21.5。 |
| 高 | `com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.21.5` | 宿主未显式声明；校验器传递引入 | 与校验器一起查，即使业务上传的是 JSON，也要满足当前依赖解析。 |
| 中 | `com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.21.5` | Web JSON starter 传递引入，宿主有效版本未知 | Jackson 配套核查。 |
| 待处理 | `com.fasterxml.jackson.module:jackson-module-parameter-names:2.21.5` | 用户已确认内网仓库没有整个组件；不是仅缺少 2.21.5 | 是 starter 的传递依赖，业务 POM 没有直接声明。需验证排除方案，当前未修改 POM。 |
| 中 | `org.springframework:spring-jdbc:6.1.4` | 血缘直接声明；宿主未显式声明，可能已经经 MyBatis 等引入 | 需要的是血缘所用 JDBC 能力；宿主已有相容版本则复用，不据此要求升级整个 Spring。 |
| 中 | `jakarta.validation:jakarta.validation-api:3.0.2` | 血缘直接声明；宿主显式管理的是另一坐标 `javax.validation:validation-api:2.0.1.Final` | 两者不能替代。宿主 validation starter 也可能已传递引入 Jakarta API，查有效树后再判断是否新增。 |

已相同的 `com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.21.5` 无需作为新增项；但必须与上面的 core/databind/annotations 一起核对。完整坐标及测试依赖附在同目录 TXT 中。

### 用户回查补充：parameter-names 整个组件缺失

用户确认内网仓库没有 `com.fasterxml.jackson.module:jackson-module-parameter-names` 这个组件。引入链为 `val-web → spring-boot-starter-web:3.2.3 → spring-boot-starter-json:3.2.3 → jackson-module-parameter-names`。当前 Jackson BOM 将其解析版本管理为 2.21.5；BOM 负责管理版本，本身不是实际引入这项 JAR 的依赖边。因此在本工程直接 dependency 声明里看不到它，但会在 Maven 依赖树里看到。

已搜索血缘 Java 源码，没有显式引用 `ParameterNamesModule` 或 `com.fasterxml.jackson.module.paramnames`。这不能单独证明移除后全部行为兼容；应在排除后验证 JSON 请求绑定、持久化反序列化、Web 及嵌入测试。宿主自身也有 web starter 路径，未来合入时需检查所有引入路径，只排除血缘这一条不会自动排除宿主路径。本次仅更新缺失状态和来源说明，尚未修改 POM 或宣布排除验证通过。

## 2. 需要在迁入时调整或核实的版本管理

| 项目 | 血缘当前配置/解析 | 宿主源码事实 | 迁入处理 |
| --- | --- | --- | --- |
| Spring/Boot 版本管理 | 显式导入 `org.springframework.boot:spring-boot-dependencies:3.2.3` | 属性声明 Boot 3.2.3，实际导入 CTP BOM | 两个工程的属性相同，不代表完整依赖管理相同。保留血缘父 POM时查 Boot BOM；改继承宿主时重新导出合并后的树。 |
| Jackson | BOM 2.21.5；annotations 2.21；其他已用核心/模块多为 2.21.5 | jsr310 明确为 2.21.5；JAX-RS provider/base 与 JAXB 模块明确为 2.9.9；core/databind 依赖 CTP | 这是优先处理的公共库对齐项。先拿到实际树，按完整组合决定，不单独替换 databind，也不无条件把血缘 BOM 覆盖宿主全部模块。 |
| 参数校验 | starter 3.5.7；当前 provider `hibernate-validator:8.0.1.Final`、EL `tomcat-embed-el:10.1.19` | starter 同为 3.5.7，但管理项排除了 `spring-boot-starter` 等多项 | starter 版本已相同，provider/EL/Jakarta API 的有效版本和排除项仍需确认；不意味着整套 Boot 已升级至 3.5.7。 |
| 日志 | 血缘业务用 `slf4j-api:2.0.12`；POI 路径带 `log4j-api:2.21.1`；嵌入模板再排除该 Log4j API | 宿主声明 `log4j.version=2.17.1`，没有在本地 POM 直接绑定各组件版本；同时有 Log4j2 starter、API/Core、旧桥接直接引用 | 复用宿主日志后端。核实 `slf4j-api`、`log4j-api/core`、`log4j-slf4j-impl`、`log4j-slf4j2-impl` 的实际版本和保留路径；属性不足以证明生效。不要把独立候选 2.19.0 当成迁入要求。 |
| 测试发现规则 | Surefire 扫描 `**/*Test.java` | 宿主扫描 `**/test*.java` | 迁入后合并两种模式，否则可能构建成功但漏跑血缘测试。两侧 Surefire 都是 2.22.2，不是新增版本问题。 |
| 测试 starter scope | 血缘是 `test` | `val-start` 中是 `provided` | 合并时明确各模块测试 classpath；保留血缘测试依赖的 test 范围，不把整个测试栈作为业务运行新增项。 |
| 编译插件 | `maven-compiler-plugin:3.11.0`，release 17 | `maven-compiler-plugin:3.8.1`，source/target 17，已有 Lombok/MapStruct 处理器 | 如保留血缘父 POM，要查 3.11.0；如统一用宿主 3.8.1，需验证血缘编译，保留宿主处理器配置，不为迁移直接覆盖全局插件。 |

**不能仅添加血缘组件依赖就认定版本对齐完成。** 既有隔离消费者验证使用当时的接入 profile；2026-10-31 起 profile 改为 `com.icbc.lineage:val-web`，组件加载配置源码合入宿主 `val-start`，源码按七模块合入时则不需要这份 profile。此前未导入血缘 BOM 的解析请求出现 YAML 2.18.3、Jackson jdk8/jsr310/parameter-names 2.15.4、EL 10.1.48、Hibernate Validator 8.0.3.Final、commons-codec 1.16.0，因精确版本未在本地缓存而停止。这说明宿主需要自身版本管理，不能继承被依赖项目父 POM 的整套管理效果；不代表其他版本不可用，也不是内网实际版本的结论。

隔离消费者显式导入血缘父 POM 的 dependencyManagement 后，同样的离线解析成功，恢复本清单的当前基线且没有传入日志后端。该导入只用于核查，不是要求把此 BOM 直接覆盖宿主；正式方案应对照 CTP，有选择地管理需要统一的坐标，再验证宿主及血缘。

## 3. 已有相同明确版本，通常直接复用

| 坐标 | 两侧一致版本 | 备注 |
| --- | --- | --- |
| `com.alibaba:druid` | 1.2.16 | 宿主已有；迁入使用共享 DataSource。 |
| `org.apache.poi:poi` | 5.2.5 | 已相同。 |
| `org.apache.poi:poi-ooxml` | 5.2.5 | 宿主根 POM 管理且 val-common 已引用，不是血缘首次新增。 |
| `org.apache.xmlbeans:xmlbeans` | 5.2.0 | 宿主已明确管理，与血缘解析一致。 |
| `commons-io:commons-io` | 2.14.0 | 已相同。 |
| `org.springframework.boot:spring-boot-starter-validation` | 3.5.7 | 制品版本相同，配套组件见上一节。 |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310` | 2.21.5 | 仅该模块已明确一致，不能代替全家族确认。 |
| `junit:junit` | 4.13.2 | 测试。 |
| `org.mockito:mockito-core` | 2.23.0 | 测试。 |
| `net.bytebuddy:byte-buddy` | 1.9.3 | 测试；agent 是另一个制品。 |
| `org.hamcrest:hamcrest-core` | 1.3 | 测试；library 是另一个制品。 |
| `org.objenesis:objenesis` | 2.6 | 血缘当前传递解析与宿主明确版本一致。 |
| `org.apache.maven.plugins:maven-surefire-plugin` | 2.22.2 | 需要合并扫描规则。 |
| `org.jacoco:jacoco-maven-plugin` | 0.8.8 | 宿主质量门禁配置应保留并合并。 |

POI 相同也不保证全部传递组件最终同版。若内网解析缺包，再按 TXT 中 POI 相关的 `commons-compress:1.25.0`、`commons-codec:1.16.1`、`poi-ooxml-lite:5.2.5`、`curvesapi:1.08` 等精确核查；目前不能把这些全部认定为宿主新增。

## 4. 仅测试/构建阶段另查

优先检查三项：

| Maven 坐标 | 差异 |
| --- | --- |
| `org.hamcrest:hamcrest-library:1.3` | 血缘父 POM直接 test 引入，宿主仅显式声明 hamcrest-core；core 不等于 library。 |
| `org.junit.vintage:junit-vintage-engine:5.10.2` | 血缘 val-web/val-start 直接 test 引入，用于在当前 JUnit Platform 测试环境运行 JUnit 4 用例；宿主未显式声明。 |
| `net.bytebuddy:byte-buddy-agent:1.14.12` | Mockito 传递依赖。宿主明确的 1.9.3 是 byte-buddy core，agent 有效版本未知。 |

血缘 `spring-boot-starter-test:3.2.3` 还解析出 Jupiter 5.10.2、JUnit Platform 1.10.2、AssertJ 3.24.2、Awaitility 4.2.0、JSONPath 2.9.0 等；宿主已有测试 starter，不应把这些一律认定新增。保留血缘测试配置时，按 TXT 的测试清单补查缺少的版本。

若继续保留血缘父 POM，还需检查这些构建插件：

```text
org.apache.maven.plugins:maven-compiler-plugin:3.11.0
org.apache.maven.plugins:maven-clean-plugin:2.5
org.apache.maven.plugins:maven-resources-plugin:2.6
org.apache.maven.plugins:maven-jar-plugin:2.4
org.apache.maven.plugins:maven-install-plugin:2.4
org.apache.maven.plugins:maven-dependency-plugin:2.8
```

除编译插件已明确不同外，其余多为血缘显式固定的基础构建/核查插件，宿主未显式固定相同坐标；不能据此认定内网没有。最终按保留的构建方式查询插件及插件自身传递依赖。

## 5. 按嵌入宿主方式，无需另外新增的项目

- 宿主已管理并引用 `org.postgresql.Driver:GaussDBV5:505.2.1.SPC0600_26.2.2`，直接复用宿主驱动和数据源。不要将独立启动模块的 `org.postgresql:postgresql` 作为迁入新增需求。指定 GaussDBV5 驱动的实际运行兼容性仍需内网验证。
- `val-start` 是独立入口，不迁入宿主入口，因此其 Boot 重打包插件与默认 Logback 不列为本次业务嵌入必查项。
- `logging-log4j2-candidate` 下的 Log4j2 2.19.0 仅为本地显式候选，不要求内网新增该版本。
- `com.icbc.lineage:val-*:1.0.0-SNAPSHOT` 是本项目产物。源码作为 reactor 模块一起构建时由项目生成；若保留 profile 引用 `val-web` 成品的接入方式，则需要先在内网构建安装/发布它及业务依赖、父 POM，并迁入启动配置源码。按源码直接合入宿主七模块时复用宿主坐标。它们不是公共第三方库。
- SQLite 与上述独立 PostgreSQL 驱动不同：它目前仍在可复用 infrastructure 模块中，不能因为不迁入 val-start 就认为 SQLite 也自动排除了。

## 6. 本次验证与后续内网取证

本次重新执行 `dependency:tree`、runtime 树及 runtime `dependency:list`，均离线成功；仅解析依赖，没有执行应用构建测试或数据库操作。原始输出在各模块 `target/migration-audit-*.txt`，日志在 `var/maven-migration-*-20261029.log`。另核对本地已安装的 9 份血缘 POM 与当前源码 POM 一致，以隔离消费者加当前基线 dependencyManagement、应用迁移模板排除项后，成功生成生产消费者树。TXT 生产部分据此提取，避免把 reactor 查询中测试路径的日志组件算进迁入业务依赖。

隔离消费者文件与成功依赖树在 `var/maven-migration-audit-20261029/`，该目录不参与应用构建。首次未导入版本管理的离线缺包记录保存在 `var/maven-migration-consumer-20261029.log`，显式管理后的成功日志是 `var/maven-migration-consumer-managed-20261029.log`。便于携带的坐标清单见 [INTRANET_MAVEN_COORDINATES.txt](INTRANET_MAVEN_COORDINATES.txt)。

在内网宿主工程根目录使用现有批准的 Maven settings 执行下面两条，取得真正的有效管理及实际版本：

```text
mvn help:effective-pom -Doutput=effective-pom.xml
mvn dependency:tree -Dverbose -DoutputFile=dependency-tree.txt
```

多模块树文件会输出在各自模块目录，至少保留 val-start、val-app、val-common 的结果；后期合并血缘后再导出新树对比。插件若没有缓存，命令本身也需要内网仓库提供对应插件。

回查时优先记录“精确坐标是否存在、可用版本、缺少的传递制品”；另提供宿主有效 Jackson 全家族、Spring、Validation、日志 API/Core/桥接版本。拿到这些即可继续按宿主实际管理做针对性调整。

历史版本选择、兼容性验证和日志排查证据见 [VAL_APP_DEPENDENCY_ALIGNMENT.md](VAL_APP_DEPENDENCY_ALIGNMENT.md)；本清单以本次当前 POM 和重新解析结果为准。
