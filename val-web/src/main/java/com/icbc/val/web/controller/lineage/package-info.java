/**
 * 血缘 HTTP 接口入口。
 * 控制器依赖 api 服务契约，负责参数接收、校验和响应；不直接操作数据库。
 * 快照过滤器固定请求版本，响应通知补充发布版本，异常处理只接管血缘接口。
 */
package com.icbc.val.web.controller.lineage;
