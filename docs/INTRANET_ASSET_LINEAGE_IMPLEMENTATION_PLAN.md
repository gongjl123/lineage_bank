# 内网资产血缘对接实施方案

2026-10-31 最新迁入方式：代码已直接对齐 `com.icbc.val` 和内网公共类型，使用[源码增量迁入清单](VAL_APP_MODEL_MIGRATION.md)。原独立返回体转换、embedding/接入 profile、LineageModuleConfig 和 LineageHostResultAdvice 已取消。本文下方这些旧接入描述仅为历史记录，不再作为操作步骤；现有业务接口约定继续有效。

日期：2026-10-29。依据：[对接内网功能改造](对接内网功能改造.docx)及本轮补充要求。实施范围为现有 `lineage-bank` 工程、本机 8770 预览服务；真实内网宿主暂不修改。

## 2026-10-31 补充要求与本次改造

本节取代下文早期“去除完整血缘按钮”和“精简页保留业务标签入口”的页面约定。继续改造独立 `lineage-bank`，内网工程参考 `../val-app/val-app` 的实际源码。

- 资产平台点击“资产视图”时，调用已有 summary 接口，展示“血缘摘要”、说明和四项统计；平台的其他页面由原系统负责，本项目不重新制作。
- 现有摘要预览页右侧增加“查看完整血缘”，定位唯一后才显示。链接带上原查询表名、可选条件、视图和服务端返回的候选节点 ID，进入 `index.html?embed=1`；支持返回摘要。加载中、未找到、同名未选择或请求失败时不提供错误对象的链接。
- 精简完整页隐藏顶部按业务标签查询区，点击字段直接查看字段上下游；不加载业务标签选择数据。独立管理页原有入口及后端 business-tags、business-lineage 接口保留。
- 沿用现有五个资产血缘接口和 `code/msg/result` 返回协议，不增加重复接口、不改变存储结构和内存索引。

内网字段对接关系：

| val-app 表对象字段 | 数据库列 | 血缘查询参数 | 要求 |
| --- | --- | --- | --- |
| `tableEnName` | `TABLE_EN_NAME` | `table_name` | 必传完整英文表名，例如 `T_EAST_YBT_JGGXB`、`BD_ORG_JGXXB`；不猜测或截取前缀 |
| `belongApp` | `BELONG_APP` | `belong_app` | 选传，直接使用 `FSIS` 等字符串值，无需另建应用 ID |
| `dbSchema` | `DB_SCHEMA` | `schema` | 选传，有值时精确匹配，空值忽略 |

参考源码：`ObjTableDTO.java`、`ObjTableEntityMapper.xml`、`ObjTableController.java`、`PlainResult.java`。宿主现有字段命名与血缘 HTTP 参数之间按上表转换，保留已交付的接口参数，避免影响现有调用方。宿主表对象主键 `id` 不作为血缘 `node_id`；后者仅在需要选择同名候选时使用接口返回值。

正常流程直接调用 summary 即可，不必先额外调用 resolve。唯一命中时从 `result.data` 取 `has_lineage`、`upstream_count`、`downstream_count`、`direct_relation_count`；`ambiguous` 时选择候选后重查，`not_found` 时显示未找到。完整页沿用已实现的定位、图和详情查询；前端自行渲染图时可调用 asset-lineage/graph。业务标签接口暂不展示入口，继续可供后续启用。

验证与交付状态见本文末尾的本次执行记录。

## 1 目标和约定

资产视图先查询血缘摘要，再进入指定表的完整血缘。完整页保留画布、方向和层级控制、字段选择、业务标签、对象详情和来源依据，隐藏独立系统的标题、全局统计和左侧选表区。导入管理和 JSON 导入保留在独立页面，并在预览入口提供访问链接。

英文表名 `table_name` 必传；所属应用 `belong_app`、业务 `schema` 选传。空白值按未传处理，有值则增加精确匹配条件。标识符匹配沿用现有英文对象的大小写归一规则，不使用模糊查询或 SQL 拼接。命中多个对象返回候选，禁止自动取第一个。仅有 DQC 元数据而没有图节点时，按未找到血缘对象处理。

默认使用现有 `mapped` 业务映射视图，同时支持 `raw`。定位同时识别当前视图对象和原始技术表别名，映射到相同节点的命中去重。候选返回实际应用、schema、表名和节点 ID；允许提交候选节点 ID 进一步确定对象，但必须验证该 ID 符合原始筛选条件。

## 2 后端接口

在可配置的 API 根路径下新增 `/asset-lineage` 接口组，沿用 `code/msg/result`、快照固定和版本响应头。

| 路径 | 用途 | 主要行为 |
| --- | --- | --- |
| `GET /asset-lineage/resolve` | 按表定位 | `table_name` 必传，应用/schema 选传；分页返回 `unique`、`ambiguous` 或 `not_found` 及候选 |
| `GET /asset-lineage/summary` | 资产血缘摘要 | 唯一对象的直接上下游数量、去重关联表列表、图内字段数和有字段关系的字段数；列表分页并提供总量 |
| `GET /asset-lineage/graph` | 完整表或字段血缘 | 增加方向、深度、预算；可选字段名；唯一定位后复用现有图查询 |
| `GET /asset-lineage/business-tags` | 字段业务标签 | 增加字段名，复用现有标签目录 |
| `GET /asset-lineage/business-lineage` | 按业务标签追踪字段 | 增加字段名及标签，保留现有 proven/legacy 语义和查询预算 |

所有接口对同名歧义和未找到状态返回显式定位结果；除 resolve 外，唯一命中时才附加摘要/图/标签数据，避免把“未定位到表”和“表存在但无直接关系”混为一谈。字段也必须精确定位；无法定位或存在歧义时给出明确错误。图边和摘要只采用已导入真实数据，不生成原型里的加工过程名称或业务描述。

查询仅操作现有不可变内存快照，不改变数据库结构、DQC 数据、文档身份、湖表映射或原始 JSON。定位从图节点筛选，选填条件的语义与条件 SQL 一致；不会每次查询扫描原始 JSON 或重新构图。

## 3 前端和预览

1. 现有 `index.html` 增加 `embed=1` 精简模式，通过 URL 接收表名、应用、schema 和可选候选 ID。共享现有画布与详情逻辑，避免维护两套血缘图。精简模式遇到空参数、未找到或同名候选时显示对应提示，禁止回落到随机首表。
2. 新增 `asset-preview.html`。2026-10-30 按最终确认，保留“血缘摘要”标题、说明，以及“有无血缘、直接上游表数、直接下游表数、直接关系条数”4 项；通过 URL 传入英文表名及可选条件。去除字段统计、模拟平台、导航、表单、资产信息、关系列表、完整血缘按钮及 iframe。同名候选和错误提示仅在需要时显示在摘要区域内；完整图继续通过 `index.html?embed=1&table_name=...` 单独访问。
3. 字段和业务标签继续使用共用详情流程；异步切换需防止旧请求覆盖新结果。路径使用相对 URL，适应内网前缀。嵌入模式不初始化写入入口及全局表搜索，独立页保持原流程。
4. 本机预览使用真实已导入数据。示例只在无初始参数时填入一张已知表，未找到时提示，不替换用户的查询条件。

## 4 顺序和验收

| 步骤 | 工作 | 完成条件 |
| --- | --- | --- |
| 1 | 保存源码、运行包及配置基线，记录数据摘要 | 回退材料可读且旧包 SHA256 核对通过 |
| 2 | 实现定位、摘要与查询适配 | 覆盖只传表名、组合条件、空白条件、多应用/多 schema 同名、映射别名、分页、空关系及异常输入 |
| 3 | 实现精简模式和资产预览页 | 候选选择、摘要到完整图、字段/标签查询、错误和重试可用；旧页面检查保持 |
| 4 | 隔离构建及 HTTP/页面检查 | Maven 完整验证和覆盖率通过；新接口在隔离服务实测，现有前端回归通过 |
| 5 | 更新本机 8770，核对运行与数据 | 运行资源与构建产物一致；文档、映射、DQC 和目录版本与更新前一致；实际表定位和查询一致 |
| 6 | 交付方案、预览链接及回退脚本 | 能按指定旧包回退；记录实际浏览器验收的结果或限制 |

## 5 回退

基线运行包为 `var/verification-artifacts/lineage-bank-473b008b64a1.jar`，SHA256 为 `473b008b64a1867dd5d9cfda19a8dc29a80d2e7f15ef84e163cd124295ecebec`。基线配置来自 `var/p20-dqc-20261028/local-start.json`，业务库为 `lineage_dqc_test_20261028`。实施证据、源码备份、配置备份和回退脚本保存在 `var/p29-intranet-assets-20261029/`。

本次不发布目录、不重新导入、不迁移存储，正常回退只需核对无在途写入任务，恢复旧运行包路径和 SHA256，按现有隐藏启动脚本重启，再核对就绪及数据摘要。回退脚本必须校验 8770 的进程归属和 JAR 哈希，只停止本工程对应进程。源码按清单逐文件恢复本轮前的内容，新文件单独列出，避免覆盖此前未提交的工作；不使用 git reset/clean。

## 6 执行记录

状态：已完成后端接口、页面、自动验证及 8770 更新；浏览器实际画面待验。运行包为 `var/verification-artifacts/lineage-bank-56f85dc02b4c.jar`，SHA256 为 `56f85dc02b4cd1a1a40485b3f2eeff8cf50dd58abac89a1027243d29cbcd64e9`。

- 完整 Maven clean verify：243 项测试通过，原覆盖率门禁通过；第三方依赖与旧包一致。
- 新页面检查通过：选填条件、带前缀链接、摘要到完整图、同名候选、分页、空结果、异常和过期响应处理、精简模式不启动写入控制器。原有五组前端检查继续通过，导入管理覆盖 27 个场景。
- 隔离 HTTP 检查使用 `/bridge/lineage/api` 路径，验证五个新接口、raw/mapped 与旧接口等价、原表别名及字段业务标签；同一临时 SQLite 数据库完成新包→旧包→新包演练。比较文档时统一为持久化的毫秒时间精度，配置比较保留内容和指纹，初始化来源时间不作为规则变化。
- 原有 DQC HTTP 检查通过，覆盖应用隔离、湖表映射、上传、更正归属、跨 schema 筛选和重启。
- 本机重启前后：文档 1,349、映射 1,321、DQC 表/字段 27/171、目录版本 5，数据和配置摘要一致。机构关系表只传表名、空白条件、精确应用/schema、中文名称，以及实际 HTBH 字段和标签与旧接口等价检查通过。
- 浏览器验收限制：Computer Use 返回 browser access host unavailable，未进行实际浏览器点击或截图验收。没有将脚本和接口检查当作实际画面验收；可直接打开下列链接检查效果。

预览地址：

- [血缘摘要](http://127.0.0.1:8770/asset-preview.html?table_name=T_EAST_YBT_JGGXB)。
- [机构关系表精简血缘页](http://127.0.0.1:8770/index.html?embed=1&table_name=T_EAST_YBT_JGGXB)。

运行回退命令，在工程根目录的 PowerShell 中执行：

```powershell
& .\var\p29-intranet-assets-20261029\rollback.ps1 -CheckOnly
& .\var\p29-intranet-assets-20261029\rollback.ps1
```

第一条只检查旧包校验和、当前进程归属和在途任务；第二条恢复基线运行包并重启、核对状态。源码备份及本轮文件清单另行保存；需要同步恢复源码时，先运行 `python var/p29-intranet-assets-20261029/source-rollback.py` 检查后续编辑，再加 `--apply`，仅恢复本轮清单中的文件。证据入口为 `var/p29-intranet-assets-20261029/verification.json`。

## 7 调用和迁入约定

只传表名即可调用：

```text
GET /api/asset-lineage/resolve?table_name=T_EAST_YBT_JGGXB
GET /api/asset-lineage/summary?table_name=T_EAST_YBT_JGGXB
GET /api/asset-lineage/graph?table_name=T_EAST_YBT_JGGXB&direction=both&depth=1
```

需要缩小范围时，追加 `belong_app=FSIS&schema=YBT`；两项可以只传任意一项。所有值通过 URL 参数编码，不拼接到 SQL。`view` 默认 `mapped`，可传 `raw`。

`resolve` 的 `result` 直接是定位结果。其余四个接口的 `result` 为 `{resolution, data}`，只有 `resolution.status=unique` 时才含 `data`；`ambiguous` 时展示 `resolution.items`，`not_found` 时展示未找到提示。返回的 `selected` 是当前视图实际节点，可能是原技术表映射后的业务表。传 `node_id` 选择候选时，原表名及选填条件仍会校验。

`resolve` 的 `offset/limit` 用于候选分页；`summary` 的 `offset/limit` 用于直接关联对象分页，候选超过 50 个时另调 `resolve` 翻页。两者 limit 均为 1～200。摘要的直接关系按上游/下游对象去重计数，不把同一连线的多份来源依据重复相加，排除表自身的关系。`field_count` 是图中实际出现的字段数，包含仅被引用及技术字段；`related_field_count` 是这些字段中具有直接来源、下游引用或自身引用的字段数，不等于 DQC 全量字段数或字段连线条数。

字段查询在 graph 增加 `field_name`；标签目录和按业务追踪均必传 `field_name`，按业务追踪另传 `tag`。标签目录按当前字段返回，继续保留 proven/legacy 两种依据范围。追踪参数允许 depth 1～100、max_nodes 1～1000、max_edges 1～5000；图有截断时沿用现有提示。

页面入口：

```text
/asset-preview.html
/index.html?embed=1&table_name=T_EAST_YBT_JGGXB
/index.html?manage=files
/index.html?manage=import
```

摘要页通过 URL 的 `table_name`、`belong_app`、`schema`、`view` 参数查询，不再显示输入表单。无初始表名时加载上述已导入表作为本地示例；指定了其他表名时始终按该值查询。完整血缘精简页可接受同源 `return_url`，跨站或脚本地址不接受。嵌入页不启动导入控制器、文件管理控制器或全局选表查询；仍可在图中展开相邻节点及查看字段。

4 项摘要复用 `GET /api/asset-lineage/summary?table_name=T_EAST_YBT_JGGXB&limit=1`，读取 `result.data.has_lineage`、`upstream_count`、`downstream_count`、`direct_relation_count`。计数为该表全部直接上下游计数，不受关系列表的分页大小影响。`table_name` 必传，`belong_app`、`schema` 可选。只有 `result.resolution.status=unique` 时展示统计；同名候选需选择，未找到或请求失败时展示提示，不能伪装为无血缘。

迁入时将血缘代码按七个 `val-*` 模块放入宿主对应模块；组件加载配置位于 `val-start` 的 `LineageModuleConfig`，返回体适配位于 `val-web`，不再依赖单独的 embedding 模块。`val-start` 的静态页面和相应 assets 需作为前端资源一并迁入。静态资源使用相对路径，默认请求页面资源所在目录的 `api/`。若宿主 API 使用其他路径，在 HTML 头部、asset-context.js 之前增加 `<meta name="lineage-api-base" content="/宿主接口路径/">`；后端 `lineage.web.api-base` 使用相同接口根路径。真实宿主的登录、权限、审计和框架页面接入仍须内网联调，本地预览不写入真实宿主。

## 2026-10-31 执行记录

已完成首节补充要求，运行包 `var/verification-artifacts/lineage-bank-9a94927c5ad2.jar`，SHA256 为 `9a94927c5ad2aea757634c099853d1cdc271bc004cf79dac2234ed2c8e26b297`。8770 已重启加载，PID 35376，启动约 53 秒。返回摘要的链接使用同源返回地址；完整页保留方向、层级、常量开关、字段搜索、节点展开及来源明细。

- `mvn -o verify`：259 项测试通过，覆盖率门禁通过；九组前端检查通过，包括链接带参数、同名选择、错误时隐藏入口、零直接关系仍可进入详情、旧响应不覆盖选择，以及精简页选字段不请求业务标签。
- 隔离 SQLite HTTP 验证通过：原表/映射表定位、选填条件、分页统计、字段图及两项业务标签接口保持；打包静态资源与源码一致，临时服务已停止。
- 真实 `val-app` common 源文件参与隔离桥接编译，验证共享池、接口前缀、单层 `PlainResult`、异常/过滤器协议及资产摘要路由。旧验证工具固定存储版本 9，本次修正为 `LineageRepository.SCHEMA_VERSION`（当前 10）；生产 Java class 和依赖与上一包完全一致，存储无迁移。
- 重启前没有活动导入任务或待处理上传；重启后文档 1,782 份、DQC、湖表映射、目录内容和版本 5、raw/mapped 统计及摘要保持。
- 实际只传英文名或增加 `belong_app=FSIS` 均可唯一定位：`T_EAST_YBT_JGGXB` 直接上游 4、下游 0、关系 4；`BD_ORG_JGXXB` 直接上游 2、下游 2、关系 4。两者是各自查询对象，不假定这两张表彼此为映射关系。
- 浏览器工具返回 `The browser access host is unavailable`，未进行实际浏览器截图/点击验收；前述前端脚本和 HTTP 验证不替代画面验收。

预览：[机构关系表摘要](http://127.0.0.1:8770/asset-preview.html?table_name=T_EAST_YBT_JGGXB)、[机构信息表摘要](http://127.0.0.1:8770/asset-preview.html?table_name=BD_ORG_JGXXB)。点击右侧“查看完整血缘”即可进入精简完整页。

本次源码备份和验证结果保存在 `var/asset-flow-20261031/`，汇总见 [verification.json](../var/asset-flow-20261031/verification.json)。上一包 `7e463fa12c40` 继续保留，回退只需恢复本次页面资源或切回该包；切包前需重新核对在途导入及当时的数据状态，不直接运行上文 P29 的更早回退脚本。
