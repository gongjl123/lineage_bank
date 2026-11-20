# 血缘系统

当前基线：七个 `val-*` Java 模块、Vue 3 三个独立组件、GaussDB 基础结构 **V14**／查询格式 **V5**（22 张血缘表）。更新日期：2026-11-17。

## 源码入口

| 内容 | 维护位置 |
| --- | --- |
| 后端源码、测试及 POM | 根目录七个 `val-*` 模块 |
| 前端三个组件、独立页面和接口封装 | [var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包](var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包/README.md) |
| 内网完整迁移包 | [var/内网迁移交付-V13-20261109/血缘内网迁移包](var/内网迁移交付-V13-20261109/血缘内网迁移包/00_迁移指南.md) |
| 当前首次安装 SQL | `deploy/血缘首次建表V14查询V5.sql`、`血缘系统初始化V14查询V5.sql`、`湖表映射初始化FSIS.sql` |
| 当前迁移操作 | [内网手工迁移指南](docs/内网手工迁移指南.md) |
| Git 纳管范围 | [Git纳管说明](docs/Git纳管说明.md) |

两个交付目录保留原名称。完整包目录名中的 V13 是历史名称，实际内容以包内 `版本说明.json` 为准。前端直接维护上述三组件目录，再由工具生成完整包中的前端副本；不要修改旧 `integration/frontend-components`，也不要由旧 `frontend/src` 覆盖回来。

## 前端开发与验证

`frontend/` 提供依赖锁、构建入口和验证夹具。Node.js >=20，安装 `frontend/package-lock.json` 锁定的依赖：

```sh
cd frontend
npm ci
npm run dev
```

预览入口：`/lineage-import.html`、`/lineage-detail.html`、`/lineage-summary.html`。后两者的业务表参数由宿主传入；详情示例可从宿主路由取参数。默认代理后端 `http://127.0.0.1:8770`，可通过环境变量 `LINEAGE_DEV_API` 修改。独立导入页自行加载应用列表，与摘要、详情页面独立。

```sh
npm test
npm run build
# 需要让本地 Java 提供预览页面时：
npm run build:java
```

浏览器检查使用模拟接口，不写业务数据库。Windows 默认使用 Edge；其他环境通过 `LINEAGE_BROWSER_PATH` 指定可用 Chromium 浏览器。内网按源码集成到已有 Vue 工程，不复制 Java 静态发布文件。

在仓库根目录打包三组件：

```sh
python -X utf8 tools/package-frontend-components.py
```

打包要求源码质量和浏览器验证通过，并核对验证时的源码摘要。

## 后端开发与迁入

后续血缘后端开发遵循 [血缘功能开发规范](docs/血缘功能开发规范.md)，包含本次流水线的六类源码规则、单测与覆盖率要求，以及新增类和测试同步迁移包的要求。仓库级执行约束见 [AGENTS.md](AGENTS.md)。

使用 JDK 17 和 Maven，从根目录构建七模块：

```sh
mvn -DskipTests package
```

此命令编译并打包后端，不自动构建前端。完整 `mvn verify` 中的真实 GaussDB 测试需要先配置独立测试连接，见 [本地测试配置](docs/本地开发与验证.md)。本机 Maven settings、真实账号密码、连接文件和测试数据不提交。

内网复用宿主启动类、数据源和鉴权；按 [迁移指南](docs/内网手工迁移指南.md) 逐文件合并。首次接入依次执行三个当前 SQL；已有库按版本升级，勿重跑首次初始化。`LINEAGE_INITIALIZE_SCHEMA=false` 表示启动时不自动创建表。

完整迁移包生成命令及 Git 范围见 [Git纳管说明](docs/Git纳管说明.md)。Word 按约定留待最后整理。
