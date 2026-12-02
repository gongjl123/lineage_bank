# 内存第四阶段：临时分配分析与限定堆验证

日期：2026-10-26。范围为独立血缘项目的 Java 代码和隔离验证。数据库主备切换、部署实施及真实 val-app 迁入继续排除，现有 8770 运行包保留。

后续耗时复核已完成六轮全量对照，未复现稳定的全程耗时回退，保留本阶段包；重复结果、查询尾延迟取舍及代码选择见[第五阶段计划与执行记录](MEMORY_PHASE5_PERFORMANCE_PLAN.md)。下文保留本阶段单次 JFR 对照的原始结果。

## 1 分析方法和改动

上一阶段完整快照的 GC 后堆已降至约 1.3 GiB，但固定 4 GiB 最大堆时，操作过程的采样峰值仍较高。本轮使用上阶段验证包作为基线，对相同 1,556 份文档运行完整 Store 工作负载，开启上限 128 MiB 的 JFR profile，并记录阶段事件。

采样显示，JDBC 驱动、SQL 解析、图 ID 的 JSON 编码、图记录构建及查询排序都是分配来源。本轮针对 SQL 解析和图 ID 编码实施两项调整：

- [LineageGraph](../lineage-domain/src/main/java/com/icbc/lineage/domain/model/lineage/graph/LineageGraph.java) 允许 mapped 视图复用 raw 图的值来源判断、不可变 SQL 分析结果及修正说明，避免在映射投影中重新解析相同逻辑。布尔关系索引同时改为按关系序号读取判断记录。
- [ValueLineageDecider](../lineage-domain/src/main/java/com/icbc/lineage/domain/model/lineage/graph/ValueLineageDecider.java) 默认关闭复用；只有声明投影无关性的判断器才可使用。原始文档集合必须相同、判断器实例必须相同、关系数量及 ID 必须对齐。[默认 Druid 实现](../lineage-infrastructure/src/main/java/com/icbc/lineage/infrastructure/lineage/sql/DruidValueLineageDecider.java) 明确启用；子类默认关闭，避免覆盖判断逻辑后意外复用旧结果。
- 稳定图 ID 的元组编码改为直接向 StringBuilder 追加 JSON 字符串、整数和分隔符，沿用 Jackson 的字符转义。保留原来的逗号空格、空值、UTF-8 和 SHA-256 规则，避免为每个普通字符串或整数创建完整 JSON 序列化器。编码器按调用创建，查询线程之间不共享可变缓冲区。

数据库 schema 仍为 9，集群协议仍为 1，接口字段和持久化格式保留，没有增加运行依赖。全量构图和事务写入方式没有改成增量提交。

## 2 同为 4 GiB 的全量对照

两个包各运行一次，使用同一源库的独立副本、`-Xms512m -Xmx4g`、相同 JFR 配置和两个持续查询线程。覆盖加载、更新还原、批次失败回滚、删除补回、未变化重导和清空重导。全部原文逐份核对，八组完整图及业务标签内容摘要一致。

JFR 仅汇总到工作负载完成事件，排除其后的完整内容摘要计算。**分配量是采样估算的累计申请量，包含随后回收的对象，不是同时占用的堆大小。**

| 指标 | 基线 | 最终包 |
| --- | ---: | ---: |
| JFR 累计分配估算，所有线程 | 91.40 GiB | 79.79 GiB |
| 其中主线程 | 约 86.8 GiB | 约 74.4 GiB |
| 整个指定工作负载耗时 | 412.59 秒 | 485.68 秒 |
| 工作负载采样堆峰值 | 3,800.79 MiB | 3,747.48 MiB |
| Windows 采样 RSS 峰值 | 4,500.71 MiB | 4,516.61 MiB |
| 组件查询 P50 | 61.85 毫秒 | 75.42 毫秒 |
| 组件查询 P95 | 105.47 毫秒 | 126.08 毫秒 |
| 组件查询 P99 | 146.88 毫秒 | 156.77 毫秒 |

累计分配估算减少约 **12.7%**，主线程约减少 **14.2%**；这次同配置工作负载耗时增加约 **17.7%**，查询耗时也较高，RSS 没有下降。因此本轮不能作为吞吐量或查询速度改善的证明。单次桌面环境对照不能确定耗时变化完全由代码引起，后续应在受控负载下复核，并同时关注 CPU、GC 和 I/O。

组件查询固定为 mapped 列搜索首 50 条，查询间的 250 毫秒等待不计入单次查询时间。它没有包含 HTTP、网络及宿主业务混合负载，不能作为生产 P95/P99。查询次数随完整工作负载时长变化，也不能当作吞吐量。

证据：[基线](../var/memory-write-phase4-before-yh2s9oic/result.json)、[最终包 4 GiB](../var/memory-write-phase4-final-4g-rumd4twx/result.json)、[基线分配汇总](../var/memory-phase4-20261026/baseline-allocations.json)、[最终包分配汇总](../var/memory-phase4-20261026/final-allocations.json)。

## 3 最终包的 3 GiB 限定堆验证

另行使用 `-Xms512m -Xmx3g` 对最终包执行同一完整写操作工作负载，未开启 JFR。验证通过：

- 1,556 份文档的更新、还原、失败回滚、删除补回、未变化重导及清空重导均完成，两个查询线程未报错。
- 原文及 raw/mapped 统计一致，八组内容摘要与基线完全一致。
- 采样堆峰值约 2,897.69 MiB，Windows 采样 RSS 峰值约 3,402.72 MiB。

随后在另一个 3 GiB JVM 中执行完整刷新：两个读线程持续读取，并显式保留长请求的旧快照；仅推进隔离库文档版本，用于触发完整重载和构图，数据内容保持不变。旧请求仍读原版本，新快照发布正确，全部旧请求结束后旧快照经显式 GC 可回收。

| 刷新场景 | GC 后堆占用，约 MiB |
| --- | ---: |
| 初始快照 | 1,291.52 |
| 新旧快照同时保留 | 2,556.27 |
| 旧请求结束并回收 | 1,290.71 |

刷新过程采样堆峰值约 2,960.64 MiB。证据：[3 GiB 写操作](../var/memory-write-phase4-final-3g-oby51jyd/result.json)、[3 GiB 完整刷新](../var/memory-write-phase4-final-refresh-3g-_c_9p0s7/result.json)。

这说明最终包在指定数据和组件工作负载下可使用 3 GiB 最大堆完成上述操作。此前未对上阶段版本做同样的 3 GiB 对照，不能据此宣称最低需求从 4 GiB 降至 3 GiB。该结果也不覆盖更大单文件、HTTP 并发、两套全量 JVM 同时承载业务或未来合并宿主负载，不作为生产规格结论。

刷新使用隔离库版本推进模拟外部发布，不执行真实第二写实例的事务，也不涉及数据库切换。真实双 JVM 协议另用四份小文档验证，最终包的上传、重复提交、版本收敛、接管、路径和前缀隔离、413/429 回归均通过，见[双 JVM 结果](../var/cluster-rehearsal-o21967nl/result.json)。

## 4 构建、归档与后续重点

最终 `mvn -o install` 和既有覆盖率检查通过，**148 项 Java 测试全部成功**，无失败、异常或跳过。新增兼容测试包括特殊字符与空常量的稳定 ID、复用时的警告与修正信息、自定义判断器保留独立判断、文档集合或判断器变化时拒绝复用，以及 Druid 子类的默认关闭策略。

最终包 SHA-256：`5221f58123e87d2f2fded1f97dd3d45d883fd2da6ea31c6efd3ba803051ec0b0`。所有接受的最终包验证均对应此摘要，归档包位于 `var/verification-artifacts/`。汇总见 [verification.json](../var/memory-phase4-20261026/verification.json)，构建日志见 [guarded-build.log](../var/memory-phase4-20261026/guarded-build.log)。

实验分阶段清理了私有数据库、提取输入、解包依赖和编译副本，保留报告、日志、有限大小的 JFR 和去重版本包。F 盘清理后可用约 46.5 GiB，见[阶段清理](../var/disk-cleanup-20261026-180900/result.json)及[最终清理](../var/disk-cleanup-20261026-182045/result.json)。旧实验工作目录需要重新生成副本后才能重跑，报告中的历史路径不表示重建产物仍在。

收尾删除离线分析辅助类时，自动审批拒绝命令，仅返回 `blocked by policy`；`analysis-classes` 中的少量编译文件已保留，未重试该删除。该情况不涉及此前已完成的大体积实验副本清理，见[收尾记录](../var/memory-phase4-20261026/cleanup-review-note.json)。

现有服务 live/ready 均为 200，仍有 1,556 份文档；运行包、源库及参考 val-app 未替换，代码尚未提交 Git。

后续重点是复核耗时取舍，针对查询中的反复筛选排序、写库序列化及驱动分配继续定位。在保留内存收益的同时改善处理时间，不把累计分配下降等同于整体性能改善。
