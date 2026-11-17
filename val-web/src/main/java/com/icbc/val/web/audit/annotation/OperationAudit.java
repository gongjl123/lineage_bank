package com.icbc.val.web.audit.annotation;

import com.icbc.val.domain.model.audit.AuditEventType;
import com.icbc.val.web.audit.targetAudit.AuditTargetResolver;
import com.icbc.val.web.audit.targetAudit.NoOpAuditTargetResolver;

import java.lang.annotation.*;

@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface OperationAudit {

    String menuCode()  default "";;

    String menuName();

    String functionCode()  default "";;

    String functionName();

    AuditEventType eventType();

    String targetKey() default "";

    /**
     * Controller 正常返回但失败的错误码
     */
    String[] failureCodes() default {};

    String targetType() default "";
    /**
     * Controller 受限取值表达式，例如 #caseUid 或 #result.result.caseUid
     */
    String targetId() default "";

    /**
     * Controller 受限取值表达式，例如 #result.result.caseTitle
     */
    String targetName() default "";

    Class<? extends AuditTargetResolver> targetResolver() default NoOpAuditTargetResolver.class;

}
