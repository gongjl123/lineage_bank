package com.icbc.val.web.audit.targetAudit;

import org.springframework.stereotype.Service;

/**
 * 未配置目标解析器时使用的标记实现
 */
@Service
public final class NoOpAuditTargetResolver implements AuditTargetResolver{

    @Override
    public AuditTarget resolve(Object targetKey) {
        return AuditTarget.empty();
    }
}
