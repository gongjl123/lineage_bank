# openGauss 应用读写与双实例验证记录

日期：2026-10-27。新包普通读写、小数据双实例、单 JVM 全量导入及相同输入条件下的完整内容核对通过。全量双实例容量、商业 GaussDB 和宿主合并负载仍未验收。

后续更新：[第八阶段](MEMORY_PHASE8_OPENGAUSS_SEARCH_PLAN.md)已进一步优化 mapped 非空搜索，并补齐全量双 JVM 只读与连续操作的内存释放验证；全量双实例写入、刷新容量现按用户要求暂缓。下文保留前一阶段的包版本、测量结果和当时未测项，最新进度以第八阶段及[工程对齐记录](VAL_APP_ENGINEERING_ALIGNMENT.md)为准。

## 范围与环境

数据库为用户虚拟机中的 **openGauss 6.0.0 build aee4abd5**，连接 `192.168.127.128:5432/regulation`。应用为 Windows Java 17 进程，通过 PostgreSQL JDBC 42.6.1 连接；本轮没有启动 Docker 应用，也没有验证商业 GaussDB 的产品兼容性。

Python V6 的 `lineage_v4` 只读，Java 使用本轮新建并登记归属的 `lineage_java_test`，schema 版本 9、表前缀 `lineage_`。原 Windows SQLite 库及 8770 运行包保留，8770 维持用户手动停止的状态。没有执行数据库主备切换、数据库重启、部署实施或真实 val-app 迁入。

密码按用户授权从匹配的 Navicat 保存连接恢复，仅保存在 Git 忽略的本地私有配置。通过子进程环境或标准输入提供给测试进程，不写入参数、日志或本报告。

## 执行顺序

1. 只读确认实际产品、数据库、账号及测试空间，记录 Python 12 张表的行数和全内容摘要。
2. 建立独立 Java 测试 schema，用两个 1 GiB JVM 验证读写、回滚、版本、上传和任务恢复。
3. 从 Python 原文只读解压导出 1,556 份 JSON，通过 Java 上传和导入 API 装载完整数据。
4. 对发现的问题先做回滚诊断、修复应用代码、构建并复测，再核对完整原文、统计、HTTP 响应和图内容摘要。
5. 按主机余量决定是否运行两个全量只读 JVM；全量双实例写入及同步刷新容量须另有测量依据。
6. 停止本轮 JVM，核对源数据及原运行包，保留证据并清理可重建实验文件；共享上传存储标记完整保留。

## 本轮发现与修复

### 连接池的实际超时与配置不一致

原代码只设置 JDBC 的秒单位属性。Druid 1.2.16 在初始化时会为零值补默认超时，实际物理连接仍可能带 10 秒网络读取超时；完整导入第二批曾出现 `SocketTimeoutException`，该事务回滚，仅保留上一批成功的 271 份文档。失败证据为 [旧包全量尝试](../var/cluster-rehearsal-opengauss-full-3eg3mm3h/result.json)。

修复在 [LineageStorageConfiguration](../lineage-infrastructure/src/main/java/com/icbc/lineage/infrastructure/config/LineageStorageConfig.java)：显式设置连接池的毫秒超时，配置为零时向此版本 Druid 传入 `-1` 以保留禁用语义；驱动属性继续使用秒，并拒绝毫秒转换溢出。实现依据可核对 [Druid 1.2.16 初始化源码](https://github.com/alibaba/druid/blob/1.2.16/core/src/main/java/com/alibaba/druid/pool/DruidDataSource.java)。没有修改数据库服务端参数。

新包实际连接 `getNetworkTimeout()` 为 0，`SELECT pg_sleep(11)` 只读查询约 11.01 秒成功，事务结束回滚，见[实际连接探针](../var/cluster-rehearsal-opengauss-pool-e7jjk3g8/result.json)。配置含义仍是长查询不使用 socket 硬超时，需要结合现有任务、租约和运行监控管理耗时。

### 批量替换缺少外键引用列索引

全量投影替换会先删除旧关系、定义和实体。引用列缺索引时，父行删除的外键检查反复扫描子表及已删除元组。修复前，在 271 文档的同一测试数据上，实体删除超过 8 秒诊断阈值而取消；事务已回滚，见[修复前](../var/gaussdb-test/diagnostics/delete-before.json)。

[JdbcLineageRepository](../lineage-infrastructure/src/main/java/com/icbc/lineage/infrastructure/lineage/repository/impl/LineageRepositoryImpl.java) 的 GaussDB 初始化分支现补建以下六个索引，名称沿用表前缀，SQLite 分支保持原有索引方案：

| 表 | 引用列 |
| --- | --- |
| documents | original_key、normalized_key |
| derivations | target |
| relations | document_id、source、target |

原有实体 `parent_id` 索引保留。新包 bootstrap 对现有 Java schema 9 也会补建；日常 `initialize-schema=false` 的实例只打开已有结构。索引不改变文档、加工定义及血缘判定规则。

补建后，同样 271 文档的实体删除约 **2.64 秒**完成，六步删除合计约 **3.58 秒**；诊断整体回滚，文档数保持 271，见[修复后](../var/gaussdb-test/diagnostics/delete-after.json)。这组结果不是严格重复性能基准，也不能据此推算任意规模的耗时。

## 构建与小数据回归

`mvn -o install` 通过，**154 项测试，0 失败、0 异常、0 跳过**，见[构建摘要](../var/gaussdb-test/compatibility-build.json)。包含新增的零超时、秒与毫秒转换及溢出回归。

本轮新包 SHA-256：`4edaf3de1bffe031977f3e35335ce01213e3fd0fb02b15dd30289d09b480f7ee`。已按摘要保留在 `var/verification-artifacts`，原运行包没有替换。

与上一阶段 `a75ca3ca…` 包逐类比对，115 个生产类中仅 `LineageStorageConfiguration` 和 `JdbcLineageRepository` 两个类发生变化，见[类摘要对照](../var/gaussdb-test/compatibility-class-diff.json)。

新包[双实例回归](../var/cluster-rehearsal-opengauss-ljs1jtn_/result.json)通过：

- A 创建上传会话、B 上传，跨实例预览、提交及任务查询，重复提交返回同一任务。
- 两实例分别写入，版本收敛，最低版本读取和未来版本拒绝。
- 更新、删除与补回；测试触发器造成真实 INSERT 失败后，业务表和发布版本全部回滚；触发器及函数随后移除。
- 配置跨实例发布、全局单任务准入，重叠任务返回 409。
- 只终止测试 A，B 等待应用租约真实到期后约 **60.44 秒**完成已登记、等待写锁的持久化任务，提交标记只有一份；A 重启后收敛。这一项覆盖排队任务接管，不宣称覆盖任意写入时刻的进程中断。
- Python 12 张表测试前后行数和内容摘要一致，测试 JVM 均已停止。

测试恢复只涉及应用租约表和应用进程，没有调整数据库拓扑、主备状态或服务器时钟。

## 全量结果

新包通过实际上传和导入 API 将 Python 的 **1,556 份原文**写入 Java 测试 schema。来源映射 1,320 条、名称字典 3,870 条也经 API 发布；没有直接复制 Python 缓存表。单 JVM 最大堆 3 GiB，四个条线批次分别提交：

| 条线 | 文档数 | 后台任务耗时，秒 |
| --- | ---: | ---: |
| east | 271 | 40.41 |
| standard | 264 | 97.31 |
| std | 98 | 115.90 |
| ybt | 923 | 219.87 |

逐份原始 JSON 的规范化内容摘要全部与 Python 源一致；raw/mapped 统计和 50 组 HTTP 对照与已接受基准一致。原始视图有 79,866 个实体、81,033 条加工定义、164,862 条来源关系；mapped 视图有 74,267 个实体，加工定义和来源关系数量相同。

### 历史路径不同，须对齐比较输入

[全量执行结果](../var/cluster-rehearsal-opengauss-full-7vr1uht6/result.json)中的原文、统计和 HTTP 检查均通过，但直接与历史 Windows 图摘要比较的断言失败，原始报告仍保留 `verified=false`。不能只凭数量一致忽略这一失败。

只读逐份排查确认两边的 1,556 份 JSON 规范化内容全部相同。其中 85 份没有 `dataset_id` 的旧格式文件，在 Windows 中保留 `lineage_merged(ybt)/first_level/...` 路径，而 Python 中为 `first_level/...`，按现有规则会得到不同文档标识。另有历史导入路径元数据差异。完整规范化文档的差异严格限于：

| 字段 | 差异数量 |
| --- | ---: |
| datasetId | 85 份文档 |
| metadata.original_dataset_id | 85 份文档 |
| metadata.filename | 143 份文档 |
| 已存提示中的 document 引用 | 203 处 |

其余规范化字段及提示内容全部一致。随后用**旧版已接受包 `a75ca3ca…`**读取独立 Windows 原文，在内存中按 Python 本次输入路径重新执行原有规范化代码并构图；没有修改原文、数据库或生产算法，也没有从摘要中排除字段。此独立预期图与新包读取实际 openGauss 数据得到的 **8 组完整摘要全部一致**，见[严格对照补充结果](../var/cluster-rehearsal-opengauss-parity-f0c2wyxq/result.json)。因此结论是相同原文及输入路径下内容一致，不能宣称不同历史路径下的文档 ID 完全相同。

后续迁移应固定输入相对路径清单；尤其是没有显式 `dataset_id` 的旧格式文件，不能只核对 JSON 内容而忽略导入名称。新的全量运行器会明确记录历史摘要是否匹配；遇到本轮已识别的路径差异，再调用独立旧包基准核对，其他差异继续拒绝通过。

### 查询与资源边界

递增导入 0 → 1,556 文档期间，单个读线程轮流查询 raw/mapped 的空、ID 和中文条件，共 **2,177 次，0 错误**。以下是混合阶段的 HTTP 样本，包含客户端及反序列化开销，不能当作全量稳定负载或生产 SLA：

| 视图 | 样本 | P50，毫秒 | P95，毫秒 | P99，毫秒 |
| --- | ---: | ---: | ---: | ---: |
| raw | 1,089 | 20.02 | 40.38 | 53.19 |
| mapped | 1,088 | 300.47 | 935.81 | 1,209.19 |

导入进程 RSS 采样峰值约 **3.38 GiB**，主机可用内存最低约 **1.98 GiB**；本次 GC 日志无 Full GC，最大记录暂停约 **142.27 毫秒**。没有触发资源中止阈值。内存数字仅对应本次单 JVM、3 GiB 堆和指定工作负载，不能据此设定生产容器内存。查询与 GC 汇总见[查询记录](../var/gaussdb-test/query-summary.json)及[GC 记录](../var/gaussdb-test/gc-summary.json)。

准备启动两个全量 JVM 时，可用内存约 **5.55 GiB**，低于预设的 **6.5 GiB** 起跑阈值，因此没有运行。全量双实例同时写入及同步刷新也未测；没有降低阈值或关闭用户应用凑容量。小数据双实例协议通过和单实例全量通过，分别记录，不合并宣称全量双实例验收完成。

## 收尾与复现

全部本轮 JVM 已退出；Python 12 张表前后行数及全内容摘要一致，原 Windows 库及原运行包摘要保持不变。Java 测试 schema 保留 1,556 份文档用于后续核对，8770、8769 仍未启动。

已按校验过的明确文件清单清理约 **0.85 GiB** 可重建文件，保留日志、结果、源码及按 SHA-256 存放的版本包，F 盘可用约 **46.46 GiB**。数据库已登记的共享目录 `var/cluster-rehearsal-opengauss-wszzm1ce/uploads` 及 `.lineage-storage-id` 完整保留，清理工具增加了归属记录保护；复用此 schema 时应继续使用这份目录，不能当成普通实验文件删除。

最终核对与源码归档清单见[总核对结果](../var/gaussdb-test/final-verification.json)。本地 `var` 包含内部测试数据和私有配置，不随源码提交；私有密码文件不纳入源码归档。

## 后期迁入 val-app

本轮改动属于应用基础设施、数据源配置和数据库索引初始化，另有测试及文档更新；并非仅修改领域业务逻辑。参考 val-app 保持不变。

后期仍使用宿主同 schema、`lineage_` 表前缀和显式血缘数据源。若复用宿主已有连接池，应在宿主配置中核对实际超时，本次自建 Druid 的参数修复不会自动覆盖宿主连接池。六个新增索引需纳入初始化或迁移 SQL，并在维护窗口验证权限和耗时。

全量常驻图、新旧快照重叠、mapped 非空搜索尾延迟及真实宿主合并负载仍需按既有计划评估。openGauss 的本地验证不替代商业 GaussDB、Linux 容器或正式合并后的容量验收。数据库主备切换持续排除。
