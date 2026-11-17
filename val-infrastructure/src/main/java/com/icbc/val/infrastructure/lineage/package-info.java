/**
 * 血缘基础设施实现。
 * 负责仓储、JSON 解析校验、SQL 分析及派生查询投影写入。
 * 事务提交与资源释放由仓储实现维护；本地数据库支持与宿主接入分开配置。
 */
package com.icbc.val.infrastructure.lineage;
