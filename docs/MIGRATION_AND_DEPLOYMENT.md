# 当前迁移与部署入口

首次接入使用基础结构 V14、查询格式 V5，共 26 张血缘表（含 4 张导入历史表）。当前操作统一见 [内网手工迁移指南](内网手工迁移指南.md)。

## 首次接入

按顺序执行 `deploy/血缘首次建表V14查询V5.sql`、`deploy/血缘系统初始化V14查询V5.sql`、`deploy/湖表映射初始化FSIS.sql`。脚本作用于实际目标 schema，不包含 DQC 两表或真实业务 JSON。

## 已有库

基础结构 V13 执行 `deploy/血缘空值兼容V13升级V14.sql`；查询 V4 执行 `deploy/查询投影V4升级V5.sql`，之后执行中文注释脚本。升级时停止全部写入实例并保留备份。V4→V5 SQL 直接补齐现有查询记录的排序表，无需为此全量重建；下次发布会转为稳定 ID。更早版本按迁移指南逐级处理。

首次安装与当前 V14/V5 的正常启动不用离线重建。历史十六进制应用标识转换等明确需要重建的场景，使用同版 `tools/PrepareQueryProjection.java`，步骤与私有连接模板见迁移指南。

## 血缘版本检查

每个后端实例默认每 30 秒检查一次数据库中的血缘版本。最近一次成功检查的结果在 90 秒内有效，达到 90 秒时实例就绪检查返回 503。可在后端 Spring 配置中通过 `lineage.cluster.refresh-interval-millis` 和 `lineage.cluster.readiness-max-age-millis` 分别覆盖这两个值，单位均为毫秒。

### 2026-11-30 内网手工同步记录

| 内网 `val-app` 修改位置 | 默认值调整（毫秒） |
| --- | --- |
| `LineageSchedulingConfig.lineageControl` 的 `@Value` | 将 `lineage.cluster.refresh-interval-millis` 从 `5000` 调为 `30000` |
| `LineageServiceImpl` 的 `readinessMaxAgeMillis` 字段和 `configureReadinessLimits` 的 `@Value` | 将两处默认值从 `30000` 调为 `90000`，共用 `DEFAULT_READINESS_MAX_AGE_MILLIS` 常量 |

如果内网 Spring 配置中已显式设置这两项，以配置值为准。同步后重启后端实例，运行 `LineageSchedulingConfigTest` 和 `ReadinessFreshnessIntegrationTest` 可分别核对调度间隔和就绪过期边界。

## 源码及验证

Java 源码按七模块维护，迁入时复用宿主公共类和数据源。前端以 `var/前端三组件交付-20261111` 内源码为唯一维护来源，完整包随打包同步。版本、回退及差异写入说明见 [查询记录增量写入优化说明](查询记录增量写入优化说明.md)、[GaussDB空字符串兼容整改说明](GaussDB空字符串兼容整改说明.md)。

真实 GaussDB、宿主登录、网关、完整宿主构建和容量需在目标环境验收。仓库里的历史验证报告仅代表报告注明的时间、源码及环境。
