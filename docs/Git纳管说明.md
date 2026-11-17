# Git 纳管与交付维护

2026-11-17 按用户确认的范围整理：七个 val-* 模块全部纳管；前端、SQL 和操作入口采用当前版本；保留 `var/内网迁移交付-V13-20261109` 与 `var/前端三组件交付-20261111` 两个目录。

## 为什么原先会漏掉前端

原 `.gitignore` 写了 `var/`，Git 会跳过整个目录，包括位于其中的最新三组件源码。文件在本机可正常运行，不代表已经进入 Git。现已只放行这两个交付目录，其余 var 历史数据仍忽略。

## 首批纳管范围

- 根 POM、README、忽略规则。
- 七个 `val-*` 的 POM、生产源码、资源、测试源码和测试资源。
- 指定三组件交付目录下的 src、examples、README、dependencies.json。
- 指定内网完整迁移包的后端增量、配置/依赖、SQL、当前前端副本、业务配置及核对资料。
- frontend 的依赖清单、锁文件、当前构建/同步入口和组件验证夹具。
- 当前 SQL、历史升级链，以及必要的导出、打包、验证工具和当前说明。
- 之前已暂存的两份 DQC 建表结构参考 SQL。

具体路径以 `tools/git-baseline-scope.json` 为准。`tools/check-git-baseline.py` 生成本次文件清单，并检查两份交付、七模块及当前 SQL 是否齐全。它只检查/导出清单，不自动提交或推送。

旧 lineage-* 模块已在此前改造中删除；首次基线应一起记录这些删除与新增 val-*，避免旧、新模块并存。旧阶段资料和未纳入范围的工具暂留本地，后续按用途处理。此前已存在于 Git 历史中的资料保留历史记录。

## 留在本地的内容

target、node_modules、dist、生成的 Java 静态资源、ZIP/JAR、验证运行输出、私有连接文件、业务 JSON/DQC 数据导出、WPS 云盘和其他 var 历史目录不进入本次源码集合。ZIP 可由受控源码重新生成，正式交付时作为附件保留。Word 按约定稍后处理。

两个指定目录保留原路径。完整包内的额外用户文件继续保留本地并排除 Git/新 ZIP；旧生成的前端和资料归档到 `var/git-maintenance-20261117/history`，不删除原始业务文件。

## 后续修改顺序

后端改根目录对应 val-*；前端直接改 `var/前端三组件交付-20261111/血缘前端三组件源码迁移包/血缘前端三组件源码迁移包`。`frontend/src` 和 `integration/frontend-components` 的旧副本已退出当前命令与首次纳管范围。API 路径集中在维护源的 `src/api/knowledgeManagement/lineageView/lineage.js`。

前端在 frontend 目录执行 `npm ci`、`npm test`、`npm run build`，再回根目录执行 `python -X utf8 tools/package-frontend-components.py`。本地 Java 需要页面时先执行 `npm run build:java`，然后构建后端。完整测试需要配置独立测试数据库；此次整理不重跑数据库初始化。

完整包使用相同前端维护源和当前七模块生成。先指定空输出目录，再对照清单更新既定交付目录：

```sh
python -X utf8 tools/build-intranet-handoff.py --reference-root <内网参考工程根目录> --out <空输出目录>/血缘内网迁移包 --mapping-patch var/内网迁移交付-V13-20261109/血缘内网迁移包/05_初始化与业务配置/湖表映射补丁.json --verification <本轮实际验证结果.json> --skip-word-guides
```

参考工程只读；内网同名文件按 diff 合并。移除候选从 integration/val-app 的固定清单生成，不再依赖个人机器旧 var 基线。完整包目录名保留 V13，包内 `版本说明.json` 明确实际 V14/V5；新库 SQL 与验收均为 22 表、119 字段。

验证报告注明验证范围，不把历史数据库报告当成本轮全量验收。提交时核对文件清单和暂存差异；push 是单独的远端操作。
