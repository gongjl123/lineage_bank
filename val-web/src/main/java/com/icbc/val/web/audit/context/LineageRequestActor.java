package com.icbc.val.web.audit.context;

import com.icbc.val.api.lineage.LineageImportActor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

@Component
public class LineageRequestActor implements LineageImportActor {

    @Override
    public String current() {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null) {
            return UNKNOWN;
        }
        Object account = request.getAttribute(AuditRequestAttributes.OPERATOR_ID, RequestAttributes.SCOPE_REQUEST);
        if (account == null || account.toString().isBlank()) {
            return UNKNOWN;
        }
        Object name = request.getAttribute(AuditRequestAttributes.OPERATOR_NAME, RequestAttributes.SCOPE_REQUEST);
        if (name instanceof String displayName && !displayName.isBlank()) {
            return displayName.strip();
        }
        return UNKNOWN;
    }
}
