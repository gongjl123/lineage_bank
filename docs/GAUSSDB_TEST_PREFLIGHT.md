# GaussDB 测试连接预检与后续验证

状态：本机 openGauss 只读预检、独立 schema 初始化及小数据双实例读写已通过；全量验证见[应用验证记录](OPENGAUSS_APPLICATION_VALIDATION.md)。本页保留只读预检的用法和历史结果。

测试目标是 GaussDB。本轮先确认实际服务器产品、版本、数据库名、驱动和可用测试 schema，然后再进行隔离普通读写与两个应用实例验证。数据库主备切换、部署实施及实际迁入 val-app 继续排除。

## 当前确认的信息

当前虚拟机地址为 `192.168.127.128`，SSH 22 和数据库 5432 端口可达。实际 JDBC 只读查询已确认 openGauss **6.0.0 build aee4abd5**，数据库为 `regulation`，当前用户为 `gaussdb`，`transaction_read_only=on`。用户提供的 Python 数据位于 `regulation.lineage_v4`。Java 选择新的 `regulation.lineage_java_test`，首次预检未发现该 schema，随后在授权测试流程中新建，见[测试 schema 选择](OPENGAUSS_JAVA_TEST_SCHEMA.md)及[首次连接结果](../var/gaussdb-preflight-4rbzjoy3/result.json)。参考 val-app 配置中的远端数据库地址此前均连接超时。

用户明确要求查找密码后，已从主机、端口和用户名完全匹配的 Navicat 保存连接恢复凭据，写入 Git 忽略的本地私有配置，并成功完成 JDBC 只读登录。密码未重置，未在聊天、运行命令或结果报告中输出，见[恢复记录](../var/gaussdb-test/credential-recovery.json)。用户随后同意使用该密码继续测试，写操作仅在新建 Java schema 中执行；8770 保持用户手动停止的状态。

## 已完成的程序准备

[Python 运行器](../tools/check-gaussdb-preflight.py)从已接受的最终包中提取 JDBC 和 JSON 依赖，并使用 Java 17 编译[只读预检程序](../tools/GaussDbPreflight.java)。`--prepare-only --expected-product openGauss` 已执行成功，当前包中的驱动为 PostgreSQL JDBC **42.6.1**；结果见[准备记录](../var/gaussdb-preflight-nv8ew1a9/result.json)。编译、类和依赖每轮约 3.19 MiB，未下载软件。

上述准备记录只说明程序和驱动可以加载；追加的实际连接已验证 PostgreSQL JDBC 42.6.1 可在本机 openGauss 上完成本轮只读查询。后续普通读写及双实例结果独立记录，商业 GaussDB 兼容性仍需分别验证。预检工具本身不修改数据库；后续应用超时和索引修复见应用验证记录，原运行包及参考 val-app 保持不变。

获得连接配置后，程序执行以下只读检查：

| 检查 | 处理 |
| --- | --- |
| 产品和版本 | 查询服务器 `version()`，分别记录 GaussDB、openGauss、PostgreSQL 或未确认；默认要求 GaussDB，可显式将本地兼容测试目标设为 openGauss，二者的验收结果分别记录 |
| 目标数据库 | 核对实际数据库名与配置中的 `expected_database`，不一致时停止后续检查 |
| 驱动 | 记录实际加载的驱动类及版本；可显式传入已有厂商驱动 JAR |
| 只读事务 | 开启 JDBC 只读事务，检查 `transaction_read_only`，全部查询结束后回滚 |
| 测试空间 | 查询指定 schema 是否可见及可见表数量，不创建 schema 或表 |

连接超时为 5 秒、socket 超时 15 秒、语句超时 10 秒。错误报告记录 SQLState 和经过脱敏的错误，不复制连接配置。账号和密码通过子进程标准输入传递，不进入命令行、准备目录或报告。

## 使用方式

仅编译和加载驱动，不连接数据库：

```powershell
python tools/check-gaussdb-preflight.py --prepare-only
```

使用本机私有配置进行只读连接预检：

```powershell
python tools/check-gaussdb-preflight.py --config C:\secure\lineage-gaussdb.json
```

[配置样例](examples/gaussdb-preflight.example.json)包含待替换的测试库名及环境变量引用。必须指定真实测试数据库和 schema，并沿用本机现有凭据。运行器会拒绝未替换的样例值。

本次连接使用 Git 忽略的 `var/gaussdb-test/connection.json`：连接 `regulation`、期望产品 `openGauss`、账号 `gaussdb`、测试 schema `lineage_java_test`，凭据已恢复并填入。该文件含私有密码，不纳入源码或结果归档。配置中的 `expected_product` 或参数 `--expected-product openGauss` 只改变本次预期产品，不将 openGauss 结果标记为 GaussDB 通过。

若目标环境要求厂商驱动，可通过 `--driver-class` 和 `--driver-jar` 指定已有本地驱动；该选项尚未在实际数据库上验证。没有自动改写 JDBC 地址或替换驱动的步骤。

## 获得连接后的顺序

1. 只读确认服务器是目标 GaussDB、数据库正确，并记录产品版本及实际驱动。
2. 在确认可独占的测试空间中初始化血缘表，验证普通新增、更新、删除、事务回滚及重启加载。
3. 装载完整数据，在两个应用 JVM 中验证版本同步、单任务准入、跨实例上传、持久化任务恢复和查询一致性。
4. 记录堆、GC、进程内存和查询分位数；保留结果与源码，按明确清单清理可重建数据。

第一步中的本机 openGauss 产品、数据库、用户和目标 schema 状态已通过只读查询确认。后续初始化、普通读写和小数据双实例流程已完成，完整数据及容量边界见[应用验证记录](OPENGAUSS_APPLICATION_VALIDATION.md)。此前 SQLite 辅助结果保留在[第七阶段记录](MEMORY_PHASE7_HTTP_CLUSTER_PLAN.md)，不替代 GaussDB 验收。
