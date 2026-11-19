package com.icbc.val.domain.model.lineage;

/** 共享任务或上传会话的存活时长与资源准入上限。 */
public record LineageSharedRecordLimitsDO(long ttlMillis, int maxActive, long maxReservedBytes) {}
