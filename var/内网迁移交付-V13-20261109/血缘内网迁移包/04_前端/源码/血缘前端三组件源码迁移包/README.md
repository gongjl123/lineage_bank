# 血缘前端三组件源码迁移包

2026-11-17 修订：本目录中的源码作为三组件迁移内容的维护来源，后续直接修改这里的 examples 和 src，再验证、打包。三个页面分别位于 examples，全部组件位于 src/components/lineage。摘要、导入、详情各自管理业务逻辑和状态。宿主可取得摘要已确认的表标识，通过路由进入独立详情页。

## 目录结构

```text
examples/
  LineageSummaryPage.vue          血缘摘要独立页面
  LineageImportPage.vue           导入独立页面
  LineageDetailPage.vue           血缘详情独立页面
src/
  components/lineage/
    LineageSummary.vue            摘要组件
    LineageImport.vue             导入组件
    LineageTableViewer.vue        详情组件
    ImportDialog.vue              导入内部表单
    GraphPanel.vue                详情图谱
    GraphFinder.vue               图内查找
    AssetResolution.vue           同名候选展示
    index.js                     三个组件导出
  api/knowledgeManagement/lineageView/lineage.js  每个接口一个具名函数，调用宿主统一 request
  assets/styles/lineage-components.scss          限定在组件内的 SCSS 样式
  utils/request.js               统一请求入口（宿主已有时直接复用）
  utils/errorCode.js             通用错误码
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

依赖 Vue 3（script setup）和宿主统一请求封装；包内参考 request 使用 Axios 1.x，SCSS 构建需要 sass，验证版本见 dependencies.json。将 src 下的文件按上述相对目录合入宿主源码，将需要的 examples 页面复制到宿主 src/views，再使用宿主现有路由和构建流程。已有同名 API、请求或样式文件时先合并，避免覆盖宿主文件。构建别名 @ 指向宿主 src，包内源码和示例的本地引用统一使用 @/，不使用 ./ 或 ../。Vue、Axios 等第三方依赖继续使用包名引入。

三个示例各自只引入对应组件：

- LineageSummaryPage.vue 引用 @/components/lineage/LineageSummary.vue。
- LineageImportPage.vue 引用 @/components/lineage/LineageImport.vue。
- LineageDetailPage.vue 引用 @/components/lineage/LineageTableViewer.vue。

组件还依赖 api、assets/styles 和 utils/lineage 下的文件，不能只复制 .vue 文件。三个页面可以分别挂载，不依赖另一个页面先运行；参数变化只更新当前页面。

examples 是可选的接入示例，不是另起一套应用：摘要示例接收宿主传入的 tableName、belongApp、schema 等参数；详情示例在宿主路由下读取 $route.query，无路由的独立挂载则接收 props。不包含测试用的输入栏和查询按钮；未传入英文表名时不发起查询，详情会显示缺参提示。导入示例展示独立导入表单。宿主已有对应业务页面时，可直接在自己的页面引用组件，不必复制 examples。

### 从摘要进入详情路由

宿主现有的“查询血缘详情”按钮通过摘要组件 ref.getDetailParams() 取得当前表信息，再使用宿主 router 跳转。LineageSummary.vue 和 LineageSummaryPage.vue 均提供此方法；只返回新的普通对象，不触发查询、跳转或修改组件状态。未加载完成、请求失败、未找到表、同名候选尚未确认或输入条件已变化时返回 null，宿主应提示先完成摘要查询/选表，不能继续使用上一次表信息。

```vue
<script setup>
import { ref } from 'vue';
import { useRouter } from 'vue-router';
import LineageSummary from '@/components/lineage/LineageSummary.vue';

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

以上按钮放在宿主资产页面；迁移包组件和 examples 不自带跳转按钮。宿主将已有 `/knowledgeManagement/dataAssetLibrary/lineageView` 路由的 component 指向复制后的 `LineageDetailPage.vue`；若配置在子路由中，按宿主已有父路径填写相对路径，不重复添加路由。本例沿用图片中的 `lineageView` 拼写。

| 地址参数 | 取值及用途 |
| --- | --- |
| tableName | 摘要使用的英文表名，必传，发送接口时由已有适配转换为 tableEnName |
| nodeId | 摘要接口 resolution.selected.id，跳转时必须保留，不能自行用表名拼接 |
| belongApp / schema | 沿用摘要的筛选条件，可为空；schema 发送接口时转换为 dbSchema |
| view | 与摘要一致，mapped 或 raw；未传时默认 mapped |
| embed | 可保留 1 供宿主控制布局；详情组件本身已是嵌入布局，不负责隐藏宿主菜单 |

交给 router 的 query 自动编码特殊字符，无需手工拼接 URL 或再次 encodeURIComponent。摘要取值只包含上述五个表身份字段，不携带 SQL、图谱结果或原始 JSON。

`LineageDetailPage.vue` 复用宿主 Vue Router 注入的 `$route`，响应式读取 query，支持图片中的 `#/…/lineageView?embed=1&tableName=…&nodeId=…`。不读取 window.location.search，不新增路由依赖或监听器。路由存在时完全以 query 为准，不用旧 props 补齐缺少的 nodeId；无路由时仍可通过 props 独立验证。地址参数变化会刷新当前图谱，直接打开或刷新详情地址也能独立查询。重复参数、非法 view、缺少表名会显示提示并停止查询；只传表名的旧地址仍支持同名候选选择。

有效 nodeId 会限定到摘要确认的具体表，不重复要求选择同名表。详情仍调用 resolve 复核标识再加载图谱；数据已删除或标识与当前条件不符时显示后端提示，不自动切换到其他同名表。后端现有接口已支持，无需修改接口或数据库。

## 三个功能的独立逻辑

### 导入

选择所属应用和 JSON 文件/目录后点击“确认导入”，本页独立完成上传会话、逐文件上传、必要校验、冲突处理、正式提交及进度查询。无冲突时，校验通过后自动调用 POST /import-sessions/{id}/submit?dryRun=false，由后端写入数据库，不需要宿主回调或其他页面参与。

导入页只保留“确认导入”主操作，点击后自动校验文件并提交，不提供独立的校验按钮。同名冲突在导入页内选择更新、新增独立来源或跳过，正式任务成功后显示“导入完成”。保留空文件跳过、上传限制、取消、错误清单和当前标签页的暂存恢复。暂存恢复使用导入专属 sessionStorage 键 lineage-independent-import-v1，一个导入页面挂载一个导入实例。

同一批次已完成预校验并选择完全部同名处理方式后，再点“确认导入”直接提交正式任务，省去选择后的重复全量预校验。后端仍复核文件哈希、更新目标和冲突有效性；新批次和失败重试继续执行预校验。

创建新上传批次前会重新读取已发布目录版本和可用应用，避免页面停留期间目录更新导致上传前被拒绝。这一步只读取目录，不触发元数据发布或血缘重建；应用已移除时保留已选文件并提示重新选择。复用已暂存批次时保持该批次原来的目录版本。

导入成功和元数据刷新只更新本组件的结果，不发出 completed 联动事件、不刷新摘要或详情、不跳转页面。

standalone 显示独立表单，不传则显示导入按钮及弹框。保留 button-text、default-application、ref.open()、close()、ready() 和 isBusy()；default-application 仅用于后端关闭应用元数据时的兼容模式。

LineageImportPage.vue 是独立导入页面，无需宿主或其他血缘页面传入业务参数。页面在 onMounted 中调用 getImportLimits、getMetadata 和 getApplications，通过统一 API 文件请求 /import-limits、/catalogs/metadata、/catalogs/applications；兼容模式改为读取 /lines。读取成功后，将 limits、metadata、applications、lines 作为 initialData 传给 LineageImport，子组件复用这份初始数据，不重复请求。初始化失败时本页显示错误并提供“重新加载”，离开页面取消尚未完成的初始化请求。

importOptions 中的 defaultApplication 只是默认选中值，初始为空，与 applications 下拉选项数组不同；列表加载成功后仍由用户选择本批次所属应用。直接引用 LineageImport 时可选传入 initial-data，未传时组件继续独立读取配置。首次加载后，导入组件在刷新元数据和创建新批次时仍读取最新目录和应用，避免使用过期配置。导入完成只显示本页结果，不触发摘要、详情或其他页面查询，也不跳转页面。

### 摘要

只调用 /asset-lineage/summary，自行完成表名定位、同名候选分页/选择、直接上下游和关系数量展示。没有“查看完整血缘”按钮，也不提供 viewer-url、open-lineage、resolved 等页面联动接口。新增只读取值方法 getDetailParams()，由宿主自行决定是否将表标识用于详情路由。

### 详情

自行按英文表名定位目标和处理同名候选，独立加载表/字段图谱、方向、层级、图内查找、缩放/拖动/展开、字段与关系依据。不需要摘要先解析表名，也不读取导入页状态。

摘要和详情分别接受 table-name、可选 belong-app、schema、node-id、view（默认 mapped）。参数变化或 ref.refresh() 只刷新当前组件。node-id 必须与当前表身份一致，切换表时清空。详情支持 height，默认 680px，传 100% 时宿主容器须有明确高度。摘要和导入的 error 事件仅通知自身错误。

## 接口与认证

src/api/knowledgeManagement/lineageView/lineage.js 按宿主示例使用具名函数，每个函数直接调用统一入口，不再使用 createLineageApi、动态接口注册表或自行封装服务地址。这里只保留 /lineage-service 业务路径；域名、端口、网关基础地址、认证和拦截器全部复用宿主 request。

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
| 摘要 | POST /asset-lineage/summary |
| 详情 | POST /asset-lineage/resolve；GET /graph、/lines；POST /nodes、/evidence、/definitions |
| 导入 | GET /import-limits、/catalogs/applications、/catalogs/metadata；POST /catalogs/metadata/preview、/catalogs/metadata/publish、/import-sessions；GET/DELETE /import-sessions/{id}；PUT /import-sessions/{id}/files/{index}；POST /import-sessions/{id}/submit；GET /import-jobs/{id}；兼容模式 GET /lines |

utils/lineage/services/response.js 保留：它由摘要、详情、导入和通用 request 共同使用，只负责 code/msg/result 解包、公共字段/分页格式转换和业务错误，没有接口路径表或单接口专属处理。table_name/belong_app/schema 转为 tableEnName/belongApp/dbSchema，offset/limit 转为 begNum/fetchNum，begNum 从 1 开始。摘要同名候选分页需要后端支持，选定后带 nodeId 回到第 1 页。单接口特有的状态展示和业务处理留在对应 Vue 或其已有控制器，不再为其提取公共类。

已移除 auth.js，组件不读取 Cookie、不设置 Token。request.js 和 errorCode.js 位于 src/utils。宿主已有统一 request 时复用现有文件，不用包内参考文件覆盖宿主的地址和登录配置。请求封装需支持普通 Axios 选项，如 signal、timeout、onUploadProgress 和原始文件上传。

兼容宿主直接返回 code/msg/result 响应体，以及通过 rawResponse 返回完整 Axios 响应；可取得版本响应头时启用读请求版本核验，仅返回响应体时正常展示。写入/上传失败不自动重放。

导入使用后端真实应用列表，没有应用时阻止校验和导入；元数据为空时明确提示。数据库写入由后端执行，前端不直连数据库。后续查询可读到已提交数据属于后端数据变化，不是页面联动。

样式统一使用 @/assets/styles/lineage-components.scss，并限制在 .lineage-feature 内；后续新增或修改样式均使用 SCSS，Vue 内联样式块使用 lang="scss"，不再新增 CSS 源文件。宿主已有 Sass 支持则直接复用，否则在构建依赖中安装 sass。图谱的 DOM 查询、请求及监听限制在当前实例，卸载时清理。源码包不包含后端、SQL、测试工具、node_modules 或编译产物。

## 验证和交付

本地维护目录为项目下 `var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包`。本地预览、质量检查、浏览器验证和 ZIP 打包均读取此目录。`tools/package-frontend-components.py` 直接将已通过验证的本目录打包，并更新交付清单、ZIP 校验值和验证报告；不会从其他开发目录复制源码覆盖这里的修改。`integration/frontend-components` 留存为此前的开发副本，不再作为这份迁移包的预览、验证或打包输入。

交付清单.json 记录文件 SHA-256、三个组件入口和三个 examples 页面。源码包旁的验证报告.json 包含目录约束、独立页面构建、导入正式提交及无联动检查。浏览器验证使用模拟后端，未向业务数据库写入测试数据。

2026-11-12 流水线整改：交付源码按截图中的默认参数顺序、无效赋值、多余分号、函数命名、函数长度不超过 200 行、禁止 debugger、一行一条语句等规则检查。图谱控制器在原文件内拆为实例方法，节点、连线、详情和依据分别处理；导入任务状态查询与结果展示分开。没有通过关闭规则、添加忽略注释或压缩代码规避检查。

本地检查覆盖 src 和 examples 中的全部 JavaScript/Vue。内网截图里另有 dual-label-node.js 和 index.vue，当前迁移包不包含这两个宿主文件，需要在原宿主工程中分别核查 styleTag 的无效赋值和 debugger。截图展示的是部分问题明细，本地通过不等于已在内网完整规则集下通过；重新提交后仍需复核流水线结果。
