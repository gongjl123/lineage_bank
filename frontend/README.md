# 三组件开发、验证与预览入口

业务源码直接维护在仓库 `var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包`，参见[三组件接入说明](../var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包/README.md)。本目录提供依赖和锁文件、构建/同步脚本、验证夹具，不是第二份迁移源码。

- `npm ci`：按锁文件安装依赖。
- `npm run dev`：从最新交付源码启动三个独立页面的本地预览。
- `npm run build`：构建最新三组件，输出到 `frontend/dist`。
- `npm run build:java`：构建后把预览资源同步到本地 `val-start` 静态目录。
- `npm test` / `npm run build:components`：源码质量检查及模拟接口的浏览器验证。
- `npm run preview`：预览最近一次构建产物。

预览路径为 `/lineage-import.html`、`/lineage-detail.html`、`/lineage-summary.html`。导入页面自行获取应用。独立预览的摘要和详情在地址后加 `?tableName=英文表名`，接入宿主时仍由宿主传入表参数。默认接口代理 `http://127.0.0.1:8770`，环境变量 `LINEAGE_DEV_API` 可修改。

`tests/fixtures/ComponentHost.vue` 仅验证宿主集成契约，不迁入内网运行代码。历史 `src` 和旧测试文件在本地暂留，已退出当前命令和首次纳管范围。

`/import-management.html` 保留“新建导入”入口；`/new-import-button.html` 单独演示在宿主工具栏挂载同一个按钮。仓库根目录执行 `python tools/package-frontend-components.py` 同时生成三组件总包和 `新建导入按钮接入包.zip`，仅接按钮时不需要复制整页。

内网使用源码合并方式，复用现有路由、菜单、统一请求和鉴权。API 全路径集中在 `src/api/lineageView/lineage.js`，旧长路径仅转发。`@` 指向宿主 `src`。无需复制本目录的独立入口、构建配置或发布文件。
