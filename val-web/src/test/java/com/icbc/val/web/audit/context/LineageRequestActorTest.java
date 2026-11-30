package com.icbc.val.web.audit.context;

import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.Assert.assertEquals;

public class LineageRequestActorTest {
    @Test
    public void testOnlyServerAuthenticatedAttributesSupplyIdentity() {
        var actor = new LineageRequestActor();
        var request = new MockHttpServletRequest();
        request.addHeader(AuditRequestAttributes.OPERATOR_ID, "forged");
        request.addHeader(AuditRequestAttributes.OPERATOR_NAME, "forged name");
        request.setAttribute(AuditRequestAttributes.OPERATOR_NAME, "display only");
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.resetRequestAttributes();
            assertEquals("未记录", actor.current());
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            assertEquals("未记录", actor.current());
            request.setAttribute(AuditRequestAttributes.OPERATOR_ID, " ");
            assertEquals("未记录", actor.current());
            request.setAttribute(AuditRequestAttributes.OPERATOR_ID, "A123");
            request.removeAttribute(AuditRequestAttributes.OPERATOR_NAME);
            assertEquals("未记录", actor.current());
            request.setAttribute(AuditRequestAttributes.OPERATOR_NAME, "  ");
            assertEquals("未记录", actor.current());
            request.setAttribute(AuditRequestAttributes.OPERATOR_NAME, " 张三 ");
            assertEquals("张三", actor.current());
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }
}
