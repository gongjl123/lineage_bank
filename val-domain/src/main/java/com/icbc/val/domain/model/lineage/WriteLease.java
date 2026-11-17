package com.icbc.val.domain.model.lineage;

/**
 * 写入者被替换后不复用旧 fencing token，保证旧写入者无法绕过提交检查。
 *
 * @param owner 当前写操作标识
 * @param fencingToken 仓储分配的隔离令牌，用于拒绝旧写入者提交
 * @param durationMillis 租约有效时长，单位为毫秒
 */
public record WriteLease(String owner, long fencingToken, long durationMillis) { }
