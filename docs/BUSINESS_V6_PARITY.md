# Java 与 Python V6 业务标签逐表核对

## 核对范围

本次核对使用本机 Python V6（8769）作为参考，回看其 `lineage/business_labels.py`、`lineage/business.py` 和相关测试，并以原始 JSON、实际 SQL 返回值判断差异。目标是核对每个字段的业务标签及其加工路径，不强制复现参考版本的明显空标签错误。

两版均包含 1,556 份文档、81,033 条加工定义、164,862 条原始关系和 1,520 张有加工定义的表。其中 85 份旧格式文档的导入目录前缀不同，按条线、唯一文件名和脚本名一一对应；对全部 1,556 份原始 JSON 做结构化深比较，内容全部一致。文件身份仅用于对比时对齐，不修改两端数据库中的文档 ID。

对全部有定义的表读取标签诊断的全部分页，以“文档—字段—加工路径”为键，逐项比较：

- 可选业务标签集合。
- 解析状态、解析方法及原始业务注解。
- 路径来源数量。

总计两端各 38,550 条标签路径记录，包含直接标签、候选、技术标记、空值和未解析记录。没有定义的 2,026 张纯来源表不作为业务标签生产定义。SQL 条件的格式和提示文本由不同解析器生成，不要求逐字符一致；本轮没有声称所有任意深度的业务上下游图均已逐项等价。

## 发现并修复的差异

首次逐路径对比发现 13 张表的 297 条记录有差异；其中 8 张表涉及标签结果，另有 5 张表只有表达式分类差异。

| 表 | 发现的问题与处理 |
| --- | --- |
| EAST.BD_ODS_BNWYWDBHTB | 补齐 9 条有 COALESCE 取值依据的分组标签路径 |
| GSIS_STAT.STD_TZBDXXB | 去除业务名称中保留的 `CONST:` 包装 |
| YBT.T_EAST_YBT_GRJCXXB | 支持 NVL 标签默认值，补齐“个人客户”候选 |
| YBT.T_EAST_YBT_CZXXB、YBT.T_EAST_YBT_JJKXXB | 使用 V6 明确的标签字段识别范围，避免把 TECH_LABEL_CD 的数字编码直接提升为业务名称 |
| YBT.T_EAST_YBT_DGXDFHZMX、YBT.T_EAST_YBT_GRXDFHZMX | 使用同一标签字段范围，未声明的专用描述字段保留无法确认的诊断 |
| GSIS_STAT.STD_KCPXXB | SQL 空字符串带别名和注释时识别为空值，保留与 Python 的明确差异 |

函数表达式原先仅因包含标签字段名就被归为 `reference`；现按完整字段引用判断，SUBSTR、MAX、NVL 等表达式归为 `rule`。NVL 作为有条件的默认值展开，其他尚不支持的函数保留未解析诊断。

COALESCE 分组继承要求：同组只有一个明确业务名称；SQL 取值参数全部能唯一绑定到与目标字段同名的物理字段；子路径声明的单一来源表属于这些取值来源；仅有一个符合条件的锚点。冲突、显式引用、未知别名、不同字段和无关 JOIN 不继承。没有 sources 的路径保留说明，不补造关系。

标签生产字段与 V6 的 `LABEL_FIELDS` 对应。TECH_LABEL_CD 等其他编码或自定义描述列，需要明确新增识别规则后才能作为业务显示名称追溯。直接业务注解或 CASE 返回值明确给出的编码仍可保留，并未按数字或 `STD_` 前缀做统一删除。

## 最终结果

修复包的全量数据库副本核对：1,520 张表、38,550 条记录，只有 1 条预期差异，其余 38,549 条的标签集合、状态、方法、原始注解和来源数量一致。Java 业务目录为 462 个，Python 为 463 个，Java 无独有名称。

唯一差异为 `GSIS_STAT.STD_KCPXXB::BIZ_LABEL` 的 `path_5`：Python 将 `'' AS Biz_Label /*业务标签*/` 作为业务名称，Java 根据 SQL 语法树识别为 `empty`。这是空字符串，不能作为可选业务名称。

两端原有的候选和未解析状态仍然保留。与 V6 一致表示核对范围内结果一致，并不代表缺失的上游定义已经补齐或实际业务记录的条件已经执行验证。

95 个自动化测试通过，无失败或跳过，覆盖率检查通过。新增回归覆盖 NVL 默认值、标签字段范围、分组继承与冲突、来源隔离、常量包装和带注释的空标签。

## 复核方式与记录

```powershell
# 只读两个服务和 Java SQLite 库，逐份核对原始 JSON，再逐表读取所有标签诊断分页
python tools/check-business-parity.py

# 在独立 Java 数据库副本运行修复包，同时复用首次采集的 Python 诊断核对
python tools/check-business-labels.py --java 'C:\Program Files\Java\jdk-17\bin\java.exe' `
  --parity-reference-cache var/business-v6-parity-20261025-211000
```

本机记录（均在 Git 忽略的 `var/` 中，未将原始业务数据打入源码包）：

- `var/business-v6-parity-20261025-211000/`：首次完整对比，含全部原始内容比较摘要、85 份文档路径对应关系及差异明细。
- `var/business-label-rehearsal-n3_7b40a/parity/`：最终包全量副本逐路径对比。
- `var/business-label-rehearsal-n3_7b40a/result.json`：截图字段、图统计、字典、映射及数据清单核对。
- `var/business-parity-build.log`：构建与测试日志。

8770 运行服务已更新，PID 为 28348。更新后重新从 Python 服务逐份读取全部原始 JSON、逐表读取全部标签诊断分页，结果与副本一致，仍只有上述一条预期空标签差异。运行包 SHA-256 为 `13ce2230efdb331a20c158ba0200475225dd4fd3040595a17907507f697c7164`。

运行服务完整核对记录为 `var/business-parity-upgrade-20261025-214121/parity/result.json`，明细位于同目录；上线结果为该升级目录的 `result.json`（`verified`、`parity_verified` 均为 `true`）。该目录还保存完整数据库备份 `before-upgrade.sqlite3`、运行包和旧进程参数。文档清单、图统计及六张基础数据配置表逐行内容保持一致，SQLite `quick_check` 为 `ok`，Python 8769 状态不变。

服务更新通过替换 JAR、从已有数据库重建索引生效，无须清库或重导 JSON。基础数据版本、名称字典和湖表映射保持不变。
