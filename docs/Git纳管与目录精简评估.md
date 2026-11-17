> 此文是整理前的评估快照；2026-11-17 用户已确认两个交付目录及七模块纳管，当前执行范围和入口见 [Git纳管说明](Git纳管说明.md)。

# 血缘项目 Git 纳管与目录精简评估

评估日期：2026-11-17。范围：当前本地工作区、Git 索引、构建配置、源码引用、交付脚本和文件体积；未查询远端状态，未执行数据库操作。本轮仅新增本评估，不调整业务代码、目录、Git 索引或提交记录。

## 1. 建议结论

首批纳入能够持续修改、构建、验证和生成迁移包的源码集合：七个后端模块及测试、最新三组件源码、配套 SQL、依赖锁文件、必要的验证和打包工具、当前操作说明。

历史 ZIP、解压副本、运行数据、数据库备份、编译输出不进入源码仓库。暂不以减少仓库文件为理由删除后端功能，也不把测试源码视为运行时多余文件。

前端继续以用户指定的以下目录为唯一三组件维护源，本评估不另建维护副本：

```text
var/前端三组件交付-20261111/
  血缘前端三组件源码迁移包/
    血缘前端三组件源码迁移包/
      src/
      examples/
      README.md
      dependencies.json
```

当前目录虽然位于 var 下，仍然可以纳入 Git；需要对这一小部分设置明确的忽略例外。ZIP、交付清单和验证报告继续由工具生成。

## 2. 当前发现

| 检查项 | 实际结果 | 纳管影响 |
| --- | --- | --- |
| 本地最近提交 | `1868739`，日期为 2026-10-25 | 当前工作区包含此后大量未提交修改；这不是远端最新状态的判断 |
| 七个 `val-*` 模块 | 均未被本地 Git 跟踪 | 仅提交已跟踪文件会漏掉当前后端 |
| 旧 `lineage-*` 模块 | 73 个已跟踪文件在工作区中已删除 | 首批提交需要与新增 `val-*`、父 POM 一起体现实际迁移，避免残留旧模块 |
| 最新三组件源码 | 被 `.gitignore` 的 `var/` 忽略 | 正常 `git add` 会漏掉它，需要精确放行 |
| 三组件本地预览脚本 | `var/frontend-components-validation-20261112/live-preview.cjs` 同样被忽略 | 需保留这一脚本；相邻构建目录、缓存、截图和报告不纳管 |
| 旧三组件副本 | `integration/frontend-components` 仍存在 | 不再作为当前版本维护源；不要把它当成最新代码提交 |
| 完整本地前端 | `frontend/` 与三组件迁移源码用途不同 | 当前仍承担 Java 静态预览构建、依赖安装及部分测试夹具，不能直接整体删除 |
| 全量交付工具 | `tools/build-intranet-handoff.py` 仍复制 `frontend/` | 后续生成全量包会带旧完整前端，需对齐到指定的三组件源码或明确采用分包交付 |
| 旧组件生成入口 | `frontend/package.json` 的 `build:components` 调用 `tools/build-frontend-components.cjs` | 该生成器从 `frontend/src` 写到旧 `integration/frontend-components`；应退出当前维护流程 |
| 当前数据库版本 | 生产源码要求基础结构 14、查询格式 5 | 提交时必须配套 V14/V5 SQL，不能只保留此前 V13/V4 包 |
| 本地 Maven 配置 | `.mvn/maven.config` 写死本机 Maven settings 和仓库路径 | 当前仅靠 `.git/info/exclude` 排除；应把本地配置排除规则放到共享规则中 |
| 测试连接依赖 | `GaussTestDatabase` 读取 `LINEAGE_TEST_GAUSS_CONFIG` 或本地连接文件 | 新机器跑完整测试需要专用测试数据库配置，不能靠上传真实凭据解决 |

评估开始时本地状态为：6 个已跟踪修改、2 个已暂存新增 DQC 建表参考 SQL、73 个已跟踪删除、919 个未跟踪文件。两份已暂存文件未改动。

体积统计采用文件实际字节数，排除模块的 target、前端 node_modules/dist 等生成目录：

| 内容 | 文件数 | 体积 |
| --- | ---: | ---: |
| 后端生产源码、资源及模块 POM | 308 | 1,108,338 字节 |
| 后端测试源码及测试资源 | 275 | 3,460,909 字节 |
| 最新三组件源码、示例和说明 | 28 | 184,209 字节 |
| 完整本地 `frontend/` 源码、依赖清单和测试 | 58 | 378,349 字节 |
| `deploy/` 脚本及部署参考 | 25 | 305,275 字节 |
| 全部 `tools/` 源文件 | 134 | 1,276,783 字节 |
| `var/` 历史及临时内容，排除其中 node_modules 和 .git | 76,385 | 54,216,512,784 字节，约 54.2 GB |

var 有 413 个直接子目录；统计时其中含 152 份 ZIP、2,607 份 JAR、129 份 SQLite 数据库。体积大主要来自反复验证与交付产物，不是当前业务源码。数量为评估时点快照，运行中输出会变化。

## 3. 首批应提交的内容

### 3.1 后端和构建入口

- 根目录 `pom.xml`、`.gitignore` 和整理后的 `README.md`。
- `val-api`、`val-app`、`val-common`、`val-domain`、`val-infrastructure`、`val-web`、`val-start` 的 POM、`src/main` 和 `src/test`。
- 保留 `val-infrastructure/src/main/resources/mybatis/mapper/Lineage*.xml`、`schemas/*.json`，它们是运行依赖。
- 保留 `val-start` 本地启动入口和无凭据的配置模板，使本仓库能够独立开发验证；迁入宿主时依然复用宿主启动类及数据源。
- 保留测试 JSON。`intranet-response-contracts.json` 和 `typed-response-contracts.json` 已被 DTO/转换/任务持久化测试使用，不能因文件较大或同名就直接删除。
- 排除各模块 `target/`、日志、生成的 Java 静态资源。

这里的 Git 开发仓库范围大于内网增量迁移范围。某个本地启动类不需要复制进宿主，不代表它对本仓库开发无用。

### 3.2 最新三组件前端

仅将第 1 节指定目录中的 `src/`、`examples/`、`README.md`、`dependencies.json` 纳入版本管理。

当前 API 入口为 `src/api/knowledgeManagement/lineageView/lineage.js`，样式为 `src/assets/styles/lineage-components.scss`；源码内部使用 `@/` 别名。不要从旧 `integration/frontend-components` 或 `frontend/src` 覆盖回去。

同级 `交付清单.json`、外层 ZIP、SHA256、验证报告均可重新生成，可作为版本发布附件或制品保存。它们不作为代码维护入口。

`.gitignore` 实施时应只开放上述源码和预览脚本，逐层开放其父目录，其余 var 内容继续忽略；不要整体取消 `var/` 忽略，也不要强制添加整个交付目录。

### 3.3 SQL 和业务配置

当前首次安装基线必须包括：

```text
deploy/血缘首次建表V14查询V5.sql
deploy/血缘系统初始化V14查询V5.sql
deploy/湖表映射初始化FSIS.sql
```

已有环境升级和维护至少保留：

```text
deploy/血缘空值兼容V13升级V14.sql
deploy/查询投影V4升级V5.sql
deploy/查询投影V5回退V4.sql
deploy/血缘表及字段中文注释.sql
integration/val-app/sql/lineage-acceptance.sql
integration/val-app/sql/lineage-statistics.sql
integration/val-app/sql/lineage-reference-indexes.sql
```

更早版本的升级/回退 SQL 建议保留版本记录并标为历史；已部署环境可能需要它们，体积也很小。旧版首次安装 SQL 可转为归档说明，日常文档只暴露一个当前安装入口。当前只做纳管分析，不要求重跑任何数据库脚本。

全量打包器还依赖 `--mapping-patch` 的湖表配置 JSON，并校验其摘要与湖表初始化 SQL 匹配。当前已核实 `var/intranet-handoff-20261109/湖表映射补丁.json` 与 SQL 摘要一致，它和其他历史包中的同内容副本不能全部当作无用数据遗弃。

建议只保留这一份经过确认的映射配置作为受控配置输入，实施时可对原路径做精确放行，或统一归到业务配置目录后同步调整调用。无需提交所有旧包中的副本。实际导入的 1,500 份业务 JSON、DQC 数据导出、数据库快照另做数据备份，不作为源码测试材料提交。

### 3.4 必要工具

三组件日常维护所需：

```text
tools/check-frontend-quality.cjs
tools/check-frontend-components.cjs
tools/check-standalone-import.cjs
tools/package-frontend-components.py
var/frontend-components-validation-20261112/live-preview.cjs
frontend/package.json
frontend/package-lock.json
frontend/tests/fixtures/ComponentHost.vue
```

这几个脚本实际读取 `frontend/node_modules`，浏览器检查会调用 `check-standalone-import.cjs` 并读取上述夹具。因此只提交三个 Vue 文件或只提交 ZIP，不足以在新机器验证。

后端交付和必要维护工具建议保留：

```text
tools/export-lineage-sources.py
tools/build-intranet-handoff.py
tools/PrepareQueryProjection.java
tools/prepare-query-projection.py
tools/check-val-source-integration.py
tools/ValSourceIntegrationProbe.java
integration/val-app/retired-workspace-files.json
```

这些工具须按用途注明条件：宿主对齐检查需要另行提供参考工程；GaussDB 集成检查需要测试连接；投影工具用于指定升级维护场景，不是每次启动步骤。

`tools/start-local-gaussdb.ps1` 目前写死 `lineage_java_test` 并依赖私有启动 JSON，应参数化后作为通用启动工具纳管，不能继续描述成适用所有本地 schema 的入口。

保留 `frontend/` 完整本地开发壳时，还必须保留其 package.json 中命令实际调用的工具及它们的引用依赖。`tests/workflows.test.mjs` 明确调用 9 个流程检查脚本，这些脚本又依赖 `frontend-test-source.cjs`；`test:browser` 和 `test:components` 分别调用 `check-vue-ui.cjs` 和 `check-lineage-components.cjs`。不能只删 tools 文件而保留失效的 npm 命令。

### 3.5 操作说明

优先保留并对齐当前行为的 Markdown：

- 根 README、迁移包自己的 README。
- `docs/内网手工迁移指南.md`、`docs/后端目录迁移说明.md`。
- `docs/内网血缘接口对接说明.md`、`docs/查询记录增量写入优化说明.md`。
- `docs/GaussDB空字符串兼容整改说明.md`、`docs/MIGRATION_AND_DEPLOYMENT.md`。
- 后端打包器实际引用的对齐及验证说明。

旧阶段设计、性能实验和历史问题文档可归档，但需要同步更新打包脚本及文档链接。Word、截图、重复导出图可放资料归档或发布附件，按此前约定暂不修改 Word。

## 4. 不进源码仓库或暂缓处理的内容

| 内容 | 建议 |
| --- | --- |
| `target/`、`node_modules/`、`frontend/dist/` | 忽略，构建时生成 |
| `val-start/src/main/resources/static/assets/vue/` 及同步生成的四个 HTML | 作为构建产物；保留 `frontend/scripts/sync-java.mjs` 和构建步骤 |
| `var/` 的历史交付 ZIP、解压重复源码、对照运行目录、截图、JFR、SQL 快照、SQLite/JAR/class | 本地或制品归档；仅豁免前述当前源码、预览脚本和必要配置输入 |
| `integration/frontend-components/` | 旧三组件副本退出当前维护；不当成最新代码纳入主线 |
| `integration/standalone/`、`integration/standalone-frontend/` | 旧独立验证方式；若不继续交付该模式，可与对应构建工具一起归档 |
| `tools/build-frontend-components.cjs`、`tools/export-independent-lineage.cjs` | 旧源码导出/转换入口，先退出当前 npm 和交付流程，再归档 |
| 性能探针、分阶段容量对照及旧版本专项工具 | 依据是否仍被当前命令调用筛选，独立保留有价值的验收工具；不全目录删除 |
| `.idea/`、`.vscode/`、本机 `.mvn/maven.config` | 不提交个人设置；共享格式规则可另行配置 |
| `application-local.*`、`connection.json`、`local-start.json`、真实 `.env` | 只保存在本机/环境配置中；仓库保留无凭据模板 |
| 原始业务 JSON、真实数据库备份、批次上传数据 | 数据备份体系管理；运行需要这些数据不等于源码仓库需要保存它们 |

完整本地 `frontend/` 建议首批暂留并注明“本地调试壳”。其全部可维护文件仅约 378 KB；当前 Java 预览和测试还依赖它。以后若只保留三组件，可先抽出依赖锁、预览壳和测试夹具，再退出旧页面；不要为了少几个目录先破坏可验证性。

## 5. 正式纳管前需要处理的具体问题

1. **前端来源和忽略规则。** 精确跟踪指定的最新三组件源码，保持原路径。README 当前首条链接仍指向旧 integration 副本，需更新；旧 `build:components` 命令应移除或改为当前验证/打包流程。
2. **统一全量交付入口。** `build-intranet-handoff.py` 的 04_前端仍来自完整 `frontend/`。决定继续分包还是统一包后，对齐当前三组件源，避免后续包退回旧页面。三组件自身打包器已经读取正确目录。
3. **SQL 与文档同版。** 代码 `LineageRepository.SCHEMA_VERSION` 为 14；查询读取明确要求格式 5。根 README、integration 说明、导出工具说明和手工指南部分段落仍残留 V13/V4 或 V14/V4，应统一；新库 V14/V5 为 22 张血缘表。
4. **环境可配置。** 将本机数据库 URL/schema、JDK/Maven 路径作为本地配置；保留变量说明和无凭据示例。当前未发现需要复制真实账号密码来维持源码构建的理由。
5. **可在新目录复现。** 从待提交文件集合构建，确认无需读取未纳管的旧 var 副本。前端验证不访问业务数据库；后端完整测试中真实 GaussDB 部分需配置独立测试库。覆盖率门槛保留。
6. **源码与制品衔接。** Java 的 Maven 构建目前没有自动执行前端构建；如果排除静态资源，需要在打包步骤中先运行 `npm run build:java`，或明确后端包仅提供接口、页面由宿主 Vue 承载。只运行 Maven 不会自动重建这些页面。
7. **打包输入可追溯。** 湖表补丁、版本 SQL、宿主参考工程参数和验证步骤需要记录。后端导出工具会可选读取旧 var 中的差异基线；未来应使用明确的已发布源码版本/清单，避免差异移除清单取决于个人机器历史目录。

## 6. 建议执行顺序

1. 确认首批源码白名单及当前唯一前端源，补齐共享忽略规则与配置模板。
2. 统一 README、npm 命令、打包器和 V14/V5 说明，保留当前开发测试能力。
3. 在隔离目录中用待提交文件复现前端检查、构建和所需后端检查，形成可重建的基线。
4. 以一个完整基线提交七模块迁移、新前端源、SQL 和工具；一起记录旧 `lineage-*` 删除，复核已有两份暂存 SQL。
5. 后续独立提交历史目录清理、工具归档和文档精简，使业务改动与整理改动容易审阅。
6. ZIP/JAR 和摘要作为相应版本的发布附件；每次正式交付记录对应源码提交，后续调整以源码差异为准。

本次尚未实施上述纳管和精简动作，也未执行 commit/push。建议先把约数 MB 的可维护源码和必要工具可靠纳管，再讨论释放约 54.2 GB 的历史本地空间；其中数据库备份是否可删除需要按恢复用途另行判断。
