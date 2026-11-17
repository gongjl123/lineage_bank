package com.icbc.val.web.audit.targetAudit;

/**
 * 删除等操作执行前可信目标快照解析器
 */
public interface AuditTargetResolver {

    AuditTarget resolve(Object targetKey);
}
