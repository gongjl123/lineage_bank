# openGauss Java 测试 schema 选择

状态：已在确认名称未占用后新建 `lineage_java_test`，Java schema 9 初始化及小数据双实例验证通过。后续执行结果见[应用验证记录](OPENGAUSS_APPLICATION_VALIDATION.md)。

用户提供的 Navicat 连接及实际 JDBC 只读查询已确认本地服务器为 openGauss 6.0.0，地址为 `192.168.127.128:5432`，账号为 `gaussdb`。Python V6 数据位于数据库 `regulation` 的 `lineage_v4` schema。Navicat 的初始连接库是 `postgres`，Java 实际预检已明确连接 `regulation`，见[查询结果](../var/gaussdb-preflight-4rbzjoy3/result.json)。

## 采用的方案

| 用途 | 数据库 | schema | 操作范围 |
| --- | --- | --- | --- |
| Python V6 基线 | regulation | lineage_v4 | 保留，后续仅做授权范围内的只读核对 |
| Java 验证 | regulation | lineage_java_test | 确认名称未占用后新建，运行普通读写及双实例测试 |

Java 的文档缓存、schema 版本及双实例协调结构与 Python 不同。当前 Repository 明确拒绝打开 Python V6 布局，不能把旧表直接作为 Java 数据库使用，见[存储校验实现](../lineage-infrastructure/src/main/java/com/icbc/lineage/infrastructure/lineage/repository/impl/LineageRepositoryImpl.java)。因此保留原库中的 Python schema，在同一数据库中新建 Java 测试 schema。

创建语句为 `CREATE SCHEMA lineage_java_test AUTHORIZATION gaussdb;`，语法参见 [openGauss 6.0 schema 文档](https://docs.opengauss.org/en/docs/6.0.0/docs/BriefTutorial/schema.html)。执行前已核对实际数据库是 `regulation`、账号正确、schema 名称未占用；没有用 `IF NOT EXISTS` 静默接管同名空间。再次运行工具时要求本地创建归属记录及共享存储标记匹配，不接管其他既有 schema。

Java 测试使用 `lineage_` 表前缀，两个应用实例连接同一测试 schema。此选择用于本轮测试隔离；后期迁入 val-app 仍按既定的同 schema 与表前缀方案，不改变未来宿主的设计。

## 执行进展

先用[只读预检程序](GAUSSDB_TEST_PREFLIGHT.md)核对实际服务器产品、数据库和 schema 状态。预检已支持显式选择 `openGauss`，同时保留 GaussDB 的独立识别结果；本地 openGauss 测试不标记为商业 GaussDB 目标环境验收通过。

随后只读确认 `lineage_v4` 含 1,556 文档、原文使用 zlib 压缩，记录 12 张表的行数和内容摘要。数据经 Java 上传及导入流程写入新测试 schema，没有直接复用 Python 内部表结构。旧包和修复后新包均通过小数据普通读写、真实事务回滚及双 JVM 协议验证；全量结果及边界统一记录在应用验证文档。

用户明确要求查找密码后，已从对应 Navicat 保存连接恢复凭据并写入 Git 忽略的 `var/gaussdb-test/connection.json`，JDBC 只读查询成功。该私有配置含密码，不纳入源码或结果归档；未修改密码。用户随后授权使用凭据继续验证，Java 写操作限于新建测试 schema。

数据库主备切换、部署实施及实际迁入 val-app 继续排除，8770 保持手动停止。
