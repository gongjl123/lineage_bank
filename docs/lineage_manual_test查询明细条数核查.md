# lineage_manual_test 查询明细条数核查

日期：2026-11-11。目标：`regulation.lineage_manual_test`。本次使用只读事务核查数据库及现有源码，没有修改业务代码、数据库结构、数据、统计信息或运行实例。

## 结论

未发现该 schema 漏做 V4 共享存储，也未发现查询明细因漏清理而累积的证据。此前实施的是大字段内容共享和索引精简，保留查询记录行数，并未把整张表减到七十几万条。

用户看到的 `1,360,251` 正好等于该表 `pg_class.reltuples` 中的统计估算。本次直接执行 `COUNT(*)` 得到 **1,365,896**；按视图、类型分组的精确计数相加也得到同一结果。两者相差 5,645，不能将工具中的统计估算作为精确行数。

2026-11-08 的 V3/V4 同量对照均为 1,365,896 条。当前每个 `view_name + kind` 分组的数量，与当天 `lineage_java_test` 精简后核查记录逐组一致。这是条数对照，不代表本次对两个 schema 做了全部内容指纹比对。

## 当前数据库证据

| 项目 | 本次结果 |
| --- | ---: |
| 基础存储版本 | 13 |
| 查询投影格式 | 4 |
| 业务状态与查询状态 revision/document_revision/catalog_version | 均为 8 / 5 / 3 |
| 两处 publication_id | 一致 |
| 文档数 | 1,500 |
| raw 原始视图明细 | 683,950 |
| mapped 映射视图明细 | 681,946 |
| 查询明细合计 | 1,365,896 |
| 已抽取的共享内容片段 | 59,634 |
| 非空 content_id 的明细记录 | 284,120 |
| 引用缺失共享片段的记录 | 0 |
| 没有任何记录引用的共享片段 | 0 |
| 同一视图、类型、序号重复的组 | 0 |
| 活动共享任务记录 | 0 |

数据库存在 V4 的 `content_id` 列和 `lineage_query_contents` 表，业务专用索引也已有对应的部分索引条件。核查前后业务版本没有变化。

当前两张表及其索引合计约 3.587 GiB。物理占用与逻辑行数是不同指标；本次没有做物理空闲空间测量，不能由当前占用推算可回收容量。

## 为什么仍然有一百多万条

这张表同时存储原始和映射视图。每种视图又包含血缘依据、加工定义、问题、标签分支、标签与依据的关联、标签摘要、节点和查询计划等派生记录，不是一份 JSON 对应一行。

| 类型 | 两种视图合计 |
| --- | ---: |
| BUSINESS_LINK 标签与依据关联 | 346,886 |
| EVIDENCE 血缘依据 | 306,194 |
| ISSUE 问题 | 155,816 |
| DEFINITION 加工定义 | 127,472 |
| BUSINESS_BRANCH 标签分支 | 112,214 |
| 其他类型 | 317,314 |
| 合计 | 1,365,896 |

补查原始对话后，已找到“748635”的来源：2026-11-08 22:44（北京时间），用户上传截图并提到该数字；22:46 的回复先将它换算为“74 万 8635 行，约 74.86 万行”，随后说明需要核对。22:48 的核查回复明确指出：“截图中的 748635（约 74.86 万）是数据库的统计估算行数”，并列出实际查询明细 1,365,896 行、共享内容 59,634 行。

因此，历史对话确实出现过“74.86 万行”，来源是当时截图中的估算值；同一轮核查没有得出“精简后实际行数降至七十几万”的结论。此前本报告写“不能确定来源”是尚未检索原始对话时的结论，现以本段补查结果更正。

## 业务代码核查

- `MappedLineageGraph.streamQueryRecords()`（约 292 行）明确拼接 raw 和 mapped 两套记录，再补充映射状态、映射汇总；没有实现跨视图合并为同一行。
- `LineageQueryContentCodec.split()`（约 18 行）抽取依据的 `logic`、定义的 `transform_logic`、业务分支的标签列表和诊断字段。抽取内容达到 1 KiB 才写共享表，使用 SHA-256 内容标识；较短内容仍内联。因此，不是每行都需要有 `content_id`。
- `LineageQueryRecordWriter.values()`（约 141 行）在正常写入流程调用上述拆分；`flush()`（约 99 行）检查已有内容标识，避免重复插入共享片段。
- `LineageQueryRecordWriter.merge()`（约 112 行）按记录 ID 比较，新记录插入、变化记录替换、未变化记录跳过；`write()`（约 88 行）删除不在本次完整投影中的旧记录，并清理未引用内容。不是每次导入直接追加一整套明细。
- `LineageQueryProjectionWriter.write()`（约 72 行）统一调用记录 Writer，最后写入 V4 发布标记。`LineageRepositoryImpl` 的导入、目录发布、离线投影发布均接入此 Writer，使用目标 schema 对应的表名。
- `LineageRecordReadMapper.xml`（约 83 行）批量关联共享表，`LineageReadConverter` 合并共享片段和本行内容，恢复接口明细。

现有 `LineageQueryRecordWriterTest` 已包含共享内容、重复发布不重写、变更和删除、未引用内容清理、事务失败回滚等测试。本次只读分析未重新执行 Java 测试，没有改动生产实现。

## 处理建议与复核 SQL

当前没有为此补跑 V3→V4、重新上传或重建查询投影的依据；这些操作不会把按现有设计生成的 136 万条记录变成七十几万条。

如果目标是进一步减少记录行数，需要另行评估 raw/mapped 的公共记录模型及读取改造。现有共享大字段方案与这种结构调整是两个不同层面的优化。

```sql
SELECT COUNT(*) AS exact_records
FROM lineage_manual_test.lineage_query_records;

SELECT view_name, COUNT(*) AS exact_records
FROM lineage_manual_test.lineage_query_records
GROUP BY view_name
ORDER BY view_name;

SELECT c.reltuples AS estimated_records
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'lineage_manual_test'
  AND c.relname = 'lineage_query_records';
```

证据：

- 本次只读查询结果：`var/manual-query-records-analysis-20261111.json`。
- 本次可复查脚本：`var/inspect-manual-query-records-20261111.py`，凭据只从现有本地私有配置读取。
- 原始对话摘录（含时间和来源行号）：`var/query-records-history-excerpts-20261111.json`。
- 2026-11-08 精简前后：`var/query-record-optimization-20261108/before-storage.json`、`after-storage.json`。
- 2026-11-08 精简后的分组计数：`var/query-record-count-inspection-20261108.json`。
- 实施记录：[查询明细存储精简实施计划](查询明细存储精简实施计划.md)，第 60 行明确写明 V4 保留 1,365,896 条明细；同量新库空间收益为 12.01%，不是行数减半。
