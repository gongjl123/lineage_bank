package com.icbc.val.web.audit.targetAudit;

/**
 * 审计目标快照
 */
public record  AuditTarget(String targetId, String targetName) {

    public static AuditTarget empty() {
        return new AuditTarget(null, null);
    }

    public AuditTarget merge(AuditTarget newer) {
        if (newer == null) {
            return this;
        }
        return new AuditTarget(
                newer.targetId() == null ? targetId() : newer.targetId(),
                newer.targetName() == null ? targetName() : newer.targetName()
        );
    }
}
