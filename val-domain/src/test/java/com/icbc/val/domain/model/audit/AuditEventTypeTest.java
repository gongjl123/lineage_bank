package com.icbc.val.domain.model.audit;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.audit.AuditEventType;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AuditEventTypeTest {
    @Test
    public void testLineageOperationsUseHostAuditTypesWithTargets() {
        Assert.assertTrue(AuditEventType.IMPORT.requiresTarget());
        Assert.assertTrue(AuditEventType.UPDATE.requiresTarget());
        Assert.assertTrue(AuditEventType.DELETE.requiresTarget());
        Assert.assertFalse(AuditEventType.IMPORT.isSessionEvent());
        Assert.assertTrue(AuditEventType.LOGIN_SUCCESS.isSessionEvent());
    }
}
