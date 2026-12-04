# 血缘前端三组件源码迁移包

2026-11-19 已对照内网集成源码。此目录维护血缘三组件，修改 examples 和 src 后运行验证并打包。宿主可通过摘要取得已确认的表标识，再从原有路由进入详情。

## 目录结构

```text
examples/
  importManagementPage.vue        导入管理页（复用新建导入按钮）
  newImportButtonExample.vue      将按钮单独接入宿主工具栏
  lineageSummaryPage.vue          血缘摘要独立页面
  lineageImportPage.vue           导入独立页面
  lineageDetailPage.vue           血缘详情独立页面
src/
  components/Lineage/
    lineageSummary.vue            摘要组件
    tableGraphView.vue            摘要和详情共用的血缘图视图
    lineageImport.vue             导入组件
    newImportButton.vue           新建导入按钮及弹窗入口
    lineageTableViewer.vue        详情组件
    importDialog.vue              导入内部表单
    graphPanel.vue                详情图谱
    graphFinder.vue               图内查找
    assetResolution.vue           同名候选展示
    index.js                     三个业务组件及新建导入按钮导出
  api/lineageView/lineage.js  每个接口一个具名函数，调用宿主统一 request
  assets/styles/lineage-components.scss          限定在组件内的 SCSS 样式
  api/knowledgeManagement/lineageView/lineage.js  旧导入路径的具名接口转发

  utils/lineage/
    import-state.js               导入实例自己的操作状态
    viewer-state.js               详情实例自己的图谱状态
    controllers/import.js         导入流程
    controllers/table-viewer.js   详情图谱和字段交互
    services/                    共用响应协议、版本一致性、图谱等工具
  assets/images/                 保留原有静态图片目录，目前无图片依赖
```

没有 src/lineage-import、src/lineage-summary、src/lineage-detail 目录，也没有把三个功能合在一起的页面。共用目录和通用工具不代表共用业务状态：每个组件独立创建自己的请求/版本状态，导入状态与详情状态分开，摘要状态保存在自己的组件内。

## 接入方式

依赖 Vue 3（script setup）和宿主统一请求封装；本地预览用 Axios 1.x 模拟宿主请求入口，SCSS 构建需要 sass，验证版本见 dependencies.json。将 src 下的文件按上述相对目录合入宿主源码，将需要的 examples 页面复制到宿主 src/views，再使用宿主现有路由和构建流程。同名 API 或样式文件按业务内容合并。Windows 从旧包升级时，先经临时名称把组件目录及文件改为清单中的精确大小写，再合入内容，避免两套名称并存。构建别名 @ 指向宿主 src，包内源码和示例的本地引用统一使用 @/，不使用 ./ 或 ../。Vue、Axios 等第三方依赖继续使用包名引入。

三个示例各自只引入对应组件：

- lineageSummaryPage.vue 引用 @/components/Lineage/lineageSummary.vue。
- lineageImportPage.vue 引用 @/components/Lineage/lineageImport.vue。
- lineageDetailPage.vue 引用 @/components/Lineage/lineageTableViewer.vue。

组件还依赖 api、assets/styles 和 utils/lineage 下的文件，不能只复制 .vue 文件。三个页面可以分别挂载，不依赖另一个页面先运行；参数变化只更新当前页面。

examples 是可选的接入示例，不是另起一套应用：摘要示例接收宿主传入的 tableName、belongApp、schema 等参数；详情示例在宿主路由下读取 $route.query，无路由的独立挂载则接收 props。不包含测试用的输入栏和查询按钮；未传入英文表名时不发起查询，详情会显示缺参提示。导入示例展示独立导入表单。宿主已有对应业务页面时，可直接在自己的页面引用组件，不必复制 examples。

详情页最多查询 1000 个节点、5000 条连线。“最多追踪”表示层数上限，不是实际层数。结果完整时提示已全部展示，超出层级时提示有关系未展示。摘要只查一级上下游，最多 1000 个节点、1000 条连线。

### 从摘要进入详情路由

宿主现有的“查询血缘详情”按钮通过摘要组件 ref.getDetailParams() 取得当前表信息，再使用宿主 router 跳转。lineageSummary.vue 和 lineageSummaryPage.vue 均提供此方法；只返回新的普通对象，不触发查询、跳转或修改组件状态。未加载完成、请求失败、未找到表、同名候选尚未确认或输入条件已变化时返回 null，宿主应提示先完成摘要查询/选表，不能继续使用上一次表信息。

```vue
<script setup>
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import LineageSummary from '@/components/Lineage/lineageSummary.vue';

const props = defineProps(['tableName', 'belongApp', 'schema']);
const summary = ref(null);
const router = useRouter();
const message = ref('');
function openLineageDetail() {
  const params = summary.value?.getDetailParams();
  if (!params) {
    message.value = '请等待摘要查询完成，并确认要查看的表。';
    return;
  }
  message.value = '';
  router.push({
    path: '/knowledgeManagement/dataAssetLibrary/lineageView',
    query: { embed: '1', ...params },
  });
}
</script>
<template>
  <LineageSummary ref="summary" v-bind="props" />
  <button type="button" @click="openLineageDetail">查询血缘详情</button>
  <p v-if="message" role="status">{{ message }}</p>
</template>
```

以上按钮放在宿主资产页面；迁移包组件和 examples 不自带跳转按钮。宿主将已有 `/knowledgeManagement/dataAssetLibrary/lineageView` 路由的 component 指向复制后的 `lineageDetailPage.vue`；若配置在子路由中，按宿主已有父路径填写相对路径，不重复添加路由。本例沿用图片中的 `lineageView` 拼写。

| 地址参数 | 取值及用途 |
| --- | --- |
| tableName | 摘要使用的英文表名，必传，发送接口时由已有适配转换为 tableEnName |
| nodeId | 摘要接口 resolution.selected.id，跳转时必须保留，不能自行用表名拼接 |
| belongApp / schema | 沿用摘要的筛选条件，可为空；schema 发送接口时转换为 dbSchema |
| view | 与摘要一致，mapped 或 raw；未传时默认 mapped |
| embed | 可保留 1 供宿主控制布局；详情组件本身已是嵌入布局，不负责隐藏宿主菜单 |

交给 router 的 query 自动编码特殊字符，无需手工拼接 URL 或再次 encodeURIComponent。摘要取值只包含上述五个表身份字段，不携带 SQL、图谱结果或原始 JSON。

`lineageDetailPage.vue` 复用宿主 Vue Router 注入的 `$route`，响应式读取 query，支持图片中的 `#/…/lineageView?embed=1&tableName=…&nodeId=…`。不读取 window.location.search，不新增路由依赖或监听器。路由存在时完全以 query 为准，不用旧 props 补齐缺少的 nodeId；无路由时仍可通过 props 独立验证。地址参数变化会刷新当前图谱，直接打开或刷新详情地址也能独立查询。重复参数、非法 view、缺少表名会显示提示并停止查询；只传表名的旧地址仍支持同名候选选择。

有效 nodeId 会限定到摘要确认的具体表，不重复要求选择同名表。详情仍调用 resolve 复核标识再加载图谱；数据已删除或标识与当前条件不符时显示后端提示，不自动切换到其他同名表。后端现有接口已支持，无需修改接口或数据库。

## 三个功能的独立逻辑

### 导入

选择所属应用和 JSON 文件/目录后点击“确认导入”，本页独立完成上传会话、逐文件上传、必要校验、冲突处理、正式提交及进度查询。无冲突时，校验通过后自动调用 POST /import-sessions/{id}/submit?dryRun=false，由后端写入数据库，不需要宿主回调或其他页面参与。

导入页只保留“确认导入”主操作，点击后自动校验文件并提交，不提供独立的校验按钮。同名冲突在导入页内选择更新、新增独立来源或跳过，正式任务成功后显示“导入完成”。保留空文件跳过、上传限制、取消、错误清单和当前标签页的暂存恢复。暂存恢复使用导入专属 sessionStorage 键 lineage-independent-import-v1，一个导入页面挂载一个导入实例。

同一批次已完成预校验并选择完全部同名处理方式后，再点“确认导入”直接提交正式任务，省去选择后的重复全量预校验。后端仍复核文件哈希、更新目标和冲突有效性；新批次和失败重试继续执行预校验。

创建新上传批次前会重新读取已发布目录版本和可用应用，避免页面停留期间目录更新导致上传前被拒绝。这一步只读取目录，不触发元数据发布或血缘重建；应用已移除时保留已选文件并提示重新选择。复用已暂存批次时保持该批次原来的目录版本。

导入成功只更新本组件的结果，不发出 completed 联动事件、不刷新摘要或详情、不跳转页面。

standalone 显示独立表单，不传则显示导入按钮及弹框。保留 button-text、default-application、ref.open()、close()、ready() 和 isBusy()；default-application 仅用于后端关闭应用元数据时的兼容模式。

导入管理页使用 `NewImportButton`。按钮也可在内网现有页面单独挂载，无需复制管理页；组件、可选事件和宿主自定义按钮示例见[新建导入按钮接入说明](新建导入按钮接入.md)。需要自动识别旧条线模式的宿主可沿用 `LineageImport` 的默认配置。

点击导入记录的「文件明细」打开弹框。弹框内可搜索、勾选、下载和翻页，点击「关闭明细」或按 Esc 返回批次列表。

导入管理的批次列表通过 POST 发送 `begNum`（页码，从 1 开始）和 `fetchNum`（每页条数）。文件明细通过 GET 发送 `page`、`pageSize` 和文件名搜索词 `q`。两个列表均按 `rows` 和 `total` 展示，默认每页 10 条，可选 10、20、30、40、50、100 条。

整批应用更正受理后在批次行跟踪进度。同一浏览器使用 localStorage 保存批次和任务编号，刷新时查询列表中对应的原任务。进度查询失败时可重查，执行失败时由经办人重新预检并确认。宿主接入时一并合并 `src/utils/lineage/services/batch-corrections.js`。

lineageImportPage.vue 是独立导入页面，无需宿主或其他血缘页面传入业务参数。页面在 onMounted 中调用 getImportLimits、getMetadata 和 getApplications，通过统一 API 文件请求 /import-limits、/catalogs/metadata、/catalogs/applications；兼容模式改为读取 /lines。读取成功后，将 limits、metadata、applications、lines 作为 initialData 传给 LineageImport，子组件复用这份初始数据，不重复请求。初始化失败时本页显示错误并提供“重新加载”，离开页面取消尚未完成的初始化请求。

importOptions 中的 defaultApplication 只是默认选中值，初始为空，与 applications 下拉选项数组不同；列表加载成功后仍由用户选择本批次所属应用。直接引用 LineageImport 时可选传入 initial-data，未传时组件继续独立读取配置。页面加载时自动读取应用选项。创建新批次时会读取最新目录和应用。导入完成只显示本页结果，不触发摘要、详情或其他页面查询，也不跳转页面。

### 摘要

摘要根据 `/asset-lineage/summary` 返回的节点 ID 调用 `/graph`，直接展示详情页使用的血缘图。摘要展示当前表的一级上下游节点和连线，支持拖动、缩放及适应画布。完整详情页提供方向和层级切换、字段列表及连线依据。表名命中多个对象时，可按所属应用和 schema 选择或重新选择。宿主也可以传入 `node-id` 定位。图中同名表分别保留，节点提示显示表名、所属应用和 schema。宿主可用 `getDetailParams()` 取得当前选表的详情路由参数。

### 详情

自行按英文表名定位目标和处理同名候选，支持表/字段图谱、方向、层级、图内查找、缩放与拖动。选中节点只查看详情，不会往图中追加关系。选中其他表后，点击右侧“查看该表血缘”，以该表为起点，按当前层级重新展示上下游。不需要摘要先解析表名，也不读取导入页状态。

切到其他表或字段后，图上方的“返回原表”可以直接回到进入详情时定位的表，并恢复离开时的追踪方向、层级和“显示常量”设置。连续切换多次也不需要逐级返回。宿主重新指定表或选定同名候选后，以新定位的表为原表。

表的对象详情不展示表内字段依赖条数或单独入口。需要核查某个字段时，从字段目录选择该字段，查看其来源与加工详情；有自身引用的字段仍可查看对应依据。

字段加工明细默认收起。展开“查看来源与加工详情”后沿用记录的 `sources` 和 `transform_logic` 结构，保留原路径、表达式、SQL，以及每个条件的关联类型和表别名。不再重复展示卡片上的目标字段、文档及序号；省略记录内部 ID、无内容的项与相同的映射前后来源。仅调整前端展示，不修改接口或原始记录，也不额外请求图谱。

摘要和详情分别接受 table-name、可选 belong-app、schema、node-id、view（默认 mapped）。参数变化或 ref.refresh() 只刷新当前组件。node-id 必须与当前表身份一致，切换表时清空。详情支持 height，默认 680px，传 100% 时宿主容器须有明确高度。摘要和导入的 error 事件仅通知自身错误。

## 接口与认证

src/api/lineageView/lineage.js 按宿主示例使用具名函数，每个函数直接调用统一入口，不再使用 createLineageApi、动态接口注册表或自行封装服务地址。这里只保留 /lineage-service 业务路径；域名、端口、网关基础地址、认证和拦截器全部复用宿主 request。

```js
import request from '@/utils/request';
const lineage = '/lineage-service';

export function getLineageSummary(data = {}, options = {}) {
  return request({
    ...options,
    url: lineage + '/asset-lineage/summary',
    method: 'post',
    headers: { ...options.headers, 'Content-Type': 'application/json;charset=UTF-8' },
    data,
  });
}
```

组件或自己的控制器调用对应的具名接口。options 只用于取消、超时、上传进度等请求选项，不配置服务地址。读取时的版本状态仍由每个组件自己创建，不在页面之间共享。

| 功能 | 接口（省略前缀） |
| --- | --- |
| 摘要 | POST /asset-lineage/summary、GET /graph |
| 详情 | POST /asset-lineage/resolve；GET /graph、/lines；POST /nodes、/evidence、/definitions |
| 导入 | GET /import-limits、/catalogs/applications、/catalogs/metadata；POST /import-sessions；GET/DELETE /import-sessions/{id}；PUT /import-sessions/{id}/files/{index}；POST /import-sessions/{id}/submit；GET /import-jobs/{id}；兼容模式 GET /lines |

utils/lineage/services/response.js 保留：它由摘要、详情、导入和通用 request 共同使用，只负责 code/msg/result 解包、公共字段/分页格式转换和业务错误，没有接口路径表或单接口专属处理。table_name/belong_app/schema 转为 tableEnName/belongApp/dbSchema，offset/limit 转为 begNum/fetchNum，begNum 从 1 开始。摘要同名候选分页需要后端支持，选定后带 nodeId 回到第 1 页。单接口特有的状态展示和业务处理留在对应 Vue 或其已有控制器，不再为其提取公共类。

宿主提供 `@/utils/request`、错误码、认证和登录提示。迁移包不含 `src/utils/request.js` 与 `errorCode.js`。本地预览使用独立夹具。宿主请求须透传 signal、timeout、onUploadProgress 和原始上传内容。宿主拒绝 Promise 时，API 入口将字符串转换为 Error 供页面展示，已有 Error 原样传播。

兼容宿主直接返回 code/msg/result 响应体，以及通过 rawResponse 返回完整 Axios 响应；可取得版本响应头时启用读请求版本核验，仅返回响应体时正常展示。写入/上传失败不自动重放。

导入使用后端真实应用列表，没有应用时阻止校验和导入；元数据为空时明确提示。数据库写入由后端执行，前端不直连数据库。后续查询可读到已提交数据属于后端数据变化，不是页面联动。

样式统一使用 @/assets/styles/lineage-components.scss，并限制在 .lineage-feature 内；后续新增或修改样式均使用 SCSS，Vue 内联样式块使用 lang="scss"，不再新增 CSS 源文件。宿主已有 Sass 支持则直接复用，否则在构建依赖中安装 sass。图谱的 DOM 查询、请求及监听限制在当前实例，卸载时清理。源码包不包含后端、SQL、测试工具、node_modules 或编译产物。

## 验证和交付

本地维护目录为项目下 `var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包`。本地预览、质量检查、浏览器验证和 ZIP 打包均读取此目录。`tools/package-frontend-components.py` 直接将已通过验证的本目录打包，并更新交付清单、ZIP 校验值和验证报告；不会从其他开发目录复制源码覆盖这里的修改。`integration/frontend-components` 留存为此前的开发副本，不再作为这份迁移包的预览、验证或打包输入。

交付清单.json 记录文件 SHA-256、三个组件入口和三个 examples 页面。源码包旁的验证报告.json 包含目录约束、独立页面构建、导入正式提交及无联动检查。浏览器验证使用模拟后端，未向业务数据库写入测试数据。

2026-11-12 流水线整改：交付源码按截图中的默认参数顺序、无效赋值、多余分号、函数命名、函数长度不超过 200 行、禁止 debugger、一行一条语句等规则检查。图谱控制器在原文件内拆为实例方法，节点、连线、详情和依据分别处理；导入任务状态查询与结果展示分开。没有通过关闭规则、添加忽略注释或压缩代码规避检查。

本地检查覆盖 src 和 examples 中的全部 JavaScript/Vue。内网截图里另有 dual-label-node.js 和 index.vue，当前迁移包不包含这两个宿主文件，需要在原宿主工程中分别核查 styleTag 的无效赋值和 debugger。截图展示的是部分问题明细，本地通过不等于已在内网完整规则集下通过；重新提交后仍需复核流水线结果。

导入管理页复用宿主 `@/utils/request` 和 `@/utils/downFile` 导出的 `downFileByKey(response, filename)`。四个下载操作使用与列表相同的 API 前缀及认证拦截器，宿主按 Blob 响应保存原件或 ZIP。下载已选文件时以 POST 表单字段 `items` 提交文件序号数组。
