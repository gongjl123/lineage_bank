# 内存第三阶段：图记录紧凑化与投影临时数据释放

日期：2026-10-26。本轮继续独立 `lineage-bank` 的 Java 内存分析、修改及全量回归。按用户要求，数据库主备切换已从测试计划中排除，不作为本轮待办；部署方式与真实 val-app 迁入也不在本轮范围。

后续临时分配分析和最终包的 3 GiB 组件演练见[第四阶段记录](MEMORY_PHASE4_ALLOCATIONS.md)，测试增至 148 项。下文保留本阶段基线、方法与实测数据。

## 1 定位及实现

基线为上一轮已完成原文压缩的版本。使用相同的 1,556 份文档，在源 SQLite 的隔离副本中加载完整快照，通过测试用 Java agent 获取对象浅大小，并沿引用遍历。

发现两处主要问题并完成调整：

1. mapped 图保存的 `plan::project` 引用了整个投影构建计划，使临时节点详情、分组、别名构建容器等在构图结束后仍可达。[MappedLineageGraph](../lineage-domain/src/main/java/com/icbc/lineage/domain/model/lineage/graph/MappedLineageGraph.java) 现在仅保存独立的不可变列映射和表映射器。全量引用遍历中，`ProjectionPlan` 的存活数量由 1 变为 0。
2. raw/mapped 的每条加工定义、来源关系原来各持有一个 LinkedHashMap、桶数组及一组 Entry。[GraphRecord](../lineage-domain/src/main/java/com/icbc/lineage/domain/model/lineage/graph/GraphRecord.java) 改为共享六种固定字段布局，每条记录只保存布局引用及值数组，按共享字段索引读取。字段、迭代顺序、JSON、`logic_path=null` 及不存在字段的读取语义均保留；异常字段会明确报错，避免遗漏数据。

[LineageGraph](../lineage-domain/src/main/java/com/icbc/lineage/domain/model/lineage/graph/LineageGraph.java) 在完成定义或关系的构建后转为紧凑记录。原有整批事务、SQL 判定、图算法和快照发布协议保留。数据库 schema 仍为 9，不要求数据迁移，也没有增加运行依赖。测试 agent 和反射访问参数只用于隔离分析，不进入应用包。

## 2 全量常驻对象分析

两个独立进程均使用 `-Xms256m -Xmx3g`。加载完整快照后显式 GC，随后按文档、配置、SQL 判定器、raw 图、mapped 图的固定顺序遍历根对象，同一对象只计一次。

| 对象组 | 改造前 MiB | 改造后 MiB |
| --- | ---: | ---: |
| 文档，包括原文压缩内容及规范化文档 | 419.53 | 419.53 |
| 配置 | 3.01 | 3.01 |
| SQL 判定器及缓存的新增可达对象 | 19.80 | 19.80 |
| raw 图相对前述对象的新增部分 | 571.52 | 431.70 |
| mapped 图相对前述对象的新增部分 | 683.22 | 430.66 |
| 有序根遍历合计 | 1,697.07 | 1,304.69 |
| 加载并 GC 后的整个 Java 堆 | 1,718.21 | 1,324.09 |

GC 后堆占用减少约 **394.12 MiB，22.9%**。这组数据针对当前全部 1,556 份文档，包含两套图；区别于上一轮只测原文的隔离指标。

根对象按顺序归属，因此表中的“新增部分”不是每个对象单独的 dominator retained size。遍历排除静态 JVM 数据、弱引用目标及本地内存。对象遍历自身的 IdentityHashMap 等辅助开销不计入表中，也不计入加载阶段采样峰值。SQL 缓存在这次数据中占比较小，本轮优先处理图记录和被引用的临时数据。

原始证据：[基线](../var/graph-footprint-before-full-45z2gdl0/result.json)、[新包](../var/graph-footprint-after-full-256o5j7e/result.json)。工具：[check-graph-footprint.py](../tools/check-graph-footprint.py)、[GraphFootprintProbe](../tools/GraphFootprintProbe.java)。

## 3 全量写操作与结果一致性

新旧包顺序执行相同工作负载，各使用独立 SQLite 副本和 `-Xms512m -Xmx4g`，每个包运行一次。覆盖冷启动、单文件更新及还原、批次写入失败回滚、删除补回、全部未变化重导、清空重导，并由两个线程持续查询 mapped 视图。源库的文档清单与表计数保持不变。

| 指标 | 改造前 | 改造后 |
| --- | ---: | ---: |
| 工作负载耗时，包含启动及最终原文核对 | 444.80 秒 | 387.15 秒 |
| 采样堆峰值 | 3,731.44 MiB | 3,721.46 MiB |
| Windows 采样 RSS 峰值 | 4,477.47 MiB | 4,465.32 MiB |
| GC 日志中的暂停次数 | 380 | 259 |
| GC 累计暂停 | 11.26 秒 | 7.53 秒 |
| 单次最长 GC 暂停 | 177.91 毫秒 | 220.94 毫秒 |

本次总耗时减少约 13.0%，GC 累计暂停减少约 33.1%。单次最长暂停反而增加；这些是一次本机演练的观察，不代表查询 P95/P99 或稳定吞吐量。两个查询线程带固定等待，完成查询数随工作负载时长变化，不能直接比较为吞吐量收益。

**相同 4 GiB 最大堆下，采样堆峰值仅降低约 0.27%，RSS 峰值也基本接近。** 可确认的内存收益是 GC 后保留对象减少；分配高水位仍高。GC 行为和临时分配都会影响峰值，不能将常驻对象的 22.9% 降幅套用于峰值，也不能据此缩小实际运行内存上限。

完成操作后，两个包均逐份核对全部原文，raw/mapped 统计一致。还计算了八组完整内容摘要，结果全部相同：raw 与 mapped 各自的全部节点、加工定义、来源关系，全部 mapped 节点详情，以及所有有定义表的业务标签诊断。摘要按 ID 排序并对 JSON Map 键排序，排除 JVM Map 迭代顺序差异；摘要计算位于计时与内存采样工作负载之后。

证据：[基线全量操作](../var/memory-write-phase3-before-full-uwuowa0k/result.json)、[新包全量操作](../var/memory-write-phase3-after-full-kobi5ctt/result.json)。工具：[check-memory-write.py](../tools/check-memory-write.py)、[MemoryWriteRehearsal](../tools/MemoryWriteRehearsal.java)。

## 4 全量刷新与旧快照释放

新包在单独 JVM 中加载 1,556 份文档，两个线程持续读取，并保留一个长请求的旧快照。隔离库仅推进文档版本，原文与规范化内容保持不变，用来触发一次完整文档重载及 raw/mapped 重建。

检查通过：长请求仍读取旧版本，在线引用切换到新版本，前后图统计一致；全部旧请求结束后，旧快照的弱引用经显式 GC 已清除。

| GC 后堆占用 | MiB，约 |
| --- | ---: |
| 初始单快照 | 1,325 |
| 同时保留新旧快照 | 2,627 |
| 旧请求结束并回收后 | 1,324 |

该演练最大堆为 4 GiB。它验证完整刷新、请求固定版本与旧快照可回收，不模拟真实第二个应用写事务，也不涉及数据库切换。真实两个独立 JVM 的应用协议另由 4 份小文档演练验证，不能将两者合并解释为两套全量服务并发容量已验收。

证据：[全量刷新](../var/memory-write-phase3-refresh-full-13bg7xu7/result.json)、[双 JVM HTTP 回归](../var/cluster-rehearsal-cbzuixjv/result.json)。工具：[MemoryRefreshRehearsal](../tools/MemoryRefreshRehearsal.java)。双 JVM 回归仍覆盖上传、提交、重复请求、失联任务接管、版本收敛、同 schema 前缀隔离及 413/429 请求保护；任务接管通过提前隔离库时间戳触发。

## 5 构建、范围及后续重点

最终 `mvn -o install` 成功，**143 项测试全部通过**，无失败、异常或跳过，现有覆盖率检查通过。新增测试覆盖紧凑记录的六种布局、空值、不可变性、JSON 和迭代兼容，以及投影已知字段、待映射字段和未知字段回退。

全部新包验证对应 SHA-256：`65cd4c706872abe4adc61e25a5db2a754c56c237b20abf9ebb059c11b90c5cce`。前一轮原文压缩包为本轮基线。汇总见 [verification.json](../var/memory-phase3-20261026/verification.json)，构建日志见 [final-build.log](../var/memory-phase3-20261026/final-build.log)。

空间清理更新：2026-10-26 经用户授权，已清理完成实验的私有数据库、提取输入、解包依赖及编译临时文件。结果和日志仍留在原目录并经 SHA-256 复核；不同版本测试包已按 SHA-256 去重留存在 `var/verification-artifacts/`，原位置与归档包的对应关系见[清理计划](../var/disk-cleanup-20261026-164042/plan.json)。当前运行目录、源库、必要恢复备份和本阶段构建包均保留。旧实验不能直接使用已清理的工作目录重跑，需要由保留的源数据及归档包重新生成实验副本。清理净释放约 21.1 GiB，见[清理结果](../var/disk-cleanup-20261026-164042/result.json)。

本轮没有替换现有 8770 运行包，没有改动源库或参考 val-app；原服务 live/ready 均为 200，仍有 1,556 份文档。变更保留在工作区，尚未提交 Git。

后续内存重点是规范化文档的 Map 与字符串重复、构图和序列化阶段的短期分配，以及长查询与连续更新造成的多版本叠加。当前仍保存完整 raw/mapped 图，新旧快照重叠也确实需要额外内存。后续优化应继续同时观察保留占用、分配峰值、处理耗时和查询时延，保持事务与血缘结果一致。
