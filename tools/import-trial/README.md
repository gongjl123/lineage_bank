# 导入管理本地试用

试用范围、实施计划和逐项验证步骤见[导入管理试用需求与验收](../../docs/导入管理试用需求与验收.md)。

## GaussDB 全量验收

双击[打开全量验收.cmd](打开全量验收.cmd)进入[本机验收页](http://127.0.0.1:8790/)。此入口使用本地 Ubuntu 虚拟机中的 openGauss、`regulation.lineage_manual_test` 和按需查询，Java 最大堆为 2 GiB。点击「新建导入」，选「FSIS」后提交自己的 EAST、YBT 文件。重开同一入口可以继续查看该库的批次和下载原件。启动前请打开数据库虚拟机，并确保 Python 环境有 `psycopg`。

页面服务监听 8790，Java 引擎监听 8791。批次和原件由手工验收 schema 中的 `trial_*` 表保存。Gauss 试用归档与正式任务的数据库提交同步，下载时每次读取最多 1 MiB。引擎日志在 `var/import-management-gauss-manual/engine.log`。

### DQC 中文名和湖表映射的实时查询对照

从 [血缘视图](http://127.0.0.1:8790/index.html) 可以验证正式 Java 接口。表和字段的中文名随查询按应用和 schema 批量匹配 DQC。湖表关系读取当前映射。外部修改映射后，首次需要全局计算结果的查询会自动重算派生索引，可能耗时较长。可在 [独立对照页](http://127.0.0.1:8792/) 查看六组 FSIS 样本。

启动 8790 全量验收服务后，执行 `python tools/import-trial/realtime_graph_probe.py` 可重跑对照。脚本对每个样例预热一轮，再串行测 20 轮，对照实时读取、相同响应字段的投影读取和 Java 图谱接口。完整数据保存在 `var/realtime-gauss-graph.json`。改名、停用、歧义、调整映射和索引实验都使用会话临时副本。字段索引实验记录查询及组装耗时，HTTP 对照另行计时。

## SQLite 按需验收

本地 SQLite 引擎首次启动时为现有导入数据准备查询索引。启动器默认初始堆为 256 MiB，最大堆为 2048 MiB，可用 `--heap-mib` 调整。

双击[打开导入管理.cmd](打开导入管理.cmd)进入 [SQLite 试用页](http://127.0.0.1:8786/)。从[验收样例 ZIP](http://127.0.0.1:8786/acceptance-samples.zip)取出四组 JSON，在页面中逐组提交。默认数据目录为 `var/import-management-trial`，自动回归使用 8788。

要再从零做一轮，可在仓库根目录指定一个尚不存在的目录及一对空闲端口，例如 `python tools/import-trial/launch.py --jdk 'C:/Program Files/Java/jdk-17' --home var/import-manual-round2 --port 8792 --engine-port 8793 --open`。该轮的页面和样例包均使用新端口。保留原目录可随时核查上一轮记录。

## 试用与开发启动

在这台 Windows 试用电脑上，双击同目录的「打开导入管理.cmd」即可启动服务并打开浏览器。服务已运行时，双击会直接打开页面。由该脚本启动服务时，试用期间请保持启动窗口打开。

在仓库根目录使用 JDK 17 和 Maven 运行 `mvn verify "-Djacoco.append=false"`。在 `frontend` 目录使用 Node 20 以上运行 `npm run build`。准备 Python 3.11 以上和 SQLite JDBC 驱动后，从仓库根目录启动：

```powershell
python tools/import-trial/launch.py --jdk 'C:/Program Files/Java/jdk-17'
```

在浏览器打开 `http://127.0.0.1:8786/`，点击「新建导入」，选「客户信息系统」，上传本目录的「客户主表.json」。也可从 `/sample.json` 下载这份样例。再次提交相同文件可查看重复跳过。试用目录包含客户信息、账务和支付三个应用，均配置 CUSTOMER schema。

页面和 Java 引擎仅监听本机。SQLite 保存正式任务的导入人、时间、文件清单和按 SHA-256 去重的原件，默认目录是 `var/import-management-trial`。重启时使用同一目录即可继续查看记录。新记录使用启动服务的系统账号。验证多人操作时，可在重新启动同一试用库时指定 `--operator 张三` 或 `--operator 李四`。已有记录保留原经办人。下载 ZIP 按 64 KiB 分块读取原件并输出，压缩包的目录随文件数增长。

内网接入时需在正式 Java 服务与业务数据库中实现历史接口，接入登录用户和下载权限。试用库的触发器依赖本地引擎共享记录格式。归属更正沿用 Java 服务的冲突检查、令牌确认和任务执行。

浏览器回归脚本使用独立验证实例。启动参数为 `--home var/import-management-check --port 8788 --engine-port 8789`，运行 `node tools/import-trial/check-browser.cjs`。脚本会在该验证实例创建新的批次。 失败归档、预校验和重复确认的接口验收运行 `python tools/import-trial/check-boundaries.py`。

从新的回归库验证交付给使用人的同一套样例时，运行 `node tools/import-trial/check-browser.cjs --acceptance-samples`。脚本逐字节核对同名更新前后的单个原件，并检查按匹配、勾选和整批下载的 ZIP 内容。
