package com.icbc.val.web.audit.context;

public final class AuditRequestAttributes {
    public static final String OPERATOR_ID = AuditRequestAttributes.class.getName() + ".operatorId";
    public static final String OPERATOR_NAME = AuditRequestAttributes.class.getName() + ".operatorName";

    private AuditRequestAttributes() {}
}
