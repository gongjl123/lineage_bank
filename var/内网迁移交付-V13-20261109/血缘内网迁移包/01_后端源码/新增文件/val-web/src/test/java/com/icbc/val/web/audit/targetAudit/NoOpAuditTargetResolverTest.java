package com.icbc.val.web.audit.targetAudit;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

/**
 * NoOpAuditTargetResolver 单元测试
 */
@RunWith(MockitoJUnitRunner.class)
public class NoOpAuditTargetResolverTest {

    private final NoOpAuditTargetResolver resolver = new NoOpAuditTargetResolver();

    @Test
    public void testResolve_WithNullTargetKey() {
        AuditTarget result = resolver.resolve(null);

        Assert.assertNotNull("结果不应为null", result);
        Assert.assertNull("targetId应为null", result.targetId());
        Assert.assertNull("targetName应为null", result.targetName());
    }

    @Test
    public void testResolve_WithNonNullTargetKey() {
        AuditTarget result = resolver.resolve("any-key");

        Assert.assertNotNull("结果不应为null", result);
        Assert.assertNull("targetId应为null", result.targetId());
        Assert.assertNull("targetName应为null", result.targetName());
    }

    @Test
    public void testResolve_WithObjectTargetKey() {
        AuditTarget result = resolver.resolve(new Object());

        Assert.assertNotNull("结果不应为null", result);
        Assert.assertNull("targetId应为null", result.targetId());
        Assert.assertNull("targetName应为null", result.targetName());
    }

    @Test
    public void testResolve_ShouldReturnEmptyAuditTarget() {
        AuditTarget result = resolver.resolve("anything");

        AuditTarget empty = AuditTarget.empty();
        Assert.assertEquals("应返回AuditTarget.empty()", empty, result);
    }
}
