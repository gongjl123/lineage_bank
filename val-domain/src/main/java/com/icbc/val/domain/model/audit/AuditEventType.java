package com.icbc.val.domain.model.audit;

/**
 * 审计事件类型
 *
 */
public enum AuditEventType {

    QUERY,
    CREATE,
    UPDATE,
    DELETE,
    IMPORT,
    EXPORT,
    DOWNLOAD,
    GRANT,
    EXECUTE,
    LOGIN_SUCCESS,
    LOGOUT_SUCCESS,
    PUBLISH,
    LOGIN_FAILURE;

    public boolean isSessionEvent() {
        return this == LOGIN_SUCCESS || this == LOGOUT_SUCCESS;
    }

    public boolean requiresTarget() {
        return switch (this) {
            case QUERY, CREATE, UPDATE, DELETE, IMPORT, EXPORT, DOWNLOAD, GRANT, EXECUTE -> true;
            default -> false;
        };
    }
}
