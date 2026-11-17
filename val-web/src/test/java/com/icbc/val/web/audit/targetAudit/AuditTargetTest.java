package com.icbc.val.web.audit.targetAudit;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

/**
 * AuditTarget 单元测试
 */
@RunWith(MockitoJUnitRunner.class)
public class AuditTargetTest {

    // ==================== 规范构造器测试 ====================

    @Test
    public void testConstructor_WithBothValues() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        Assert.assertEquals("targetId应正确", "T001", target.targetId());
        Assert.assertEquals("targetName应正确", "测试目标", target.targetName());
    }

    @Test
    public void testConstructor_WithNullBoth() {
        AuditTarget target = new AuditTarget(null, null);

        Assert.assertNull("targetId应为null", target.targetId());
        Assert.assertNull("targetName应为null", target.targetName());
    }

    @Test
    public void testConstructor_WithOnlyTargetId() {
        AuditTarget target = new AuditTarget("T001", null);

        Assert.assertEquals("targetId应正确", "T001", target.targetId());
        Assert.assertNull("targetName应为null", target.targetName());
    }

    @Test
    public void testConstructor_WithOnlyTargetName() {
        AuditTarget target = new AuditTarget(null, "测试目标");

        Assert.assertNull("targetId应为null", target.targetId());
        Assert.assertEquals("targetName应正确", "测试目标", target.targetName());
    }

    // ==================== empty() 静态工厂测试 ====================

    @Test
    public void testEmpty_ShouldReturnTargetWithNullFields() {
        AuditTarget target = AuditTarget.empty();

        Assert.assertNull("empty()的targetId应为null", target.targetId());
        Assert.assertNull("empty()的targetName应为null", target.targetName());
    }

    // ==================== merge() 方法测试 ====================

    @Test
    public void testMerge_WithNullNewer_ShouldReturnThis() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        AuditTarget result = target.merge(null);

        Assert.assertSame("merge(null)应返回this", target, result);
    }

    @Test
    public void testMerge_WhenNewerBothNull_ShouldKeepOriginal() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget(null, null);

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应保持原值", "测试目标", result.targetName());
    }

    @Test
    public void testMerge_WhenNewerHasBoth_ShouldUseNewer() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应使用新值", "T002", result.targetId());
        Assert.assertEquals("targetName应使用新值", "新目标", result.targetName());
    }

    @Test
    public void testMerge_WhenNewerHasOnlyId_ShouldReplaceIdKeepName() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", null);

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应替换为新值", "T002", result.targetId());
        Assert.assertEquals("targetName应保持原值", "测试目标", result.targetName());
    }

    @Test
    public void testMerge_WhenNewerHasOnlyName_ShouldKeepIdReplaceName() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget(null, "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应替换为新值", "新目标", result.targetName());
    }

    @Test
    public void testMerge_WhenOriginalBothNull_ShouldUseNewer() {
        AuditTarget target = new AuditTarget(null, null);
        AuditTarget newer = new AuditTarget("T001", "测试目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应使用新值", "T001", result.targetId());
        Assert.assertEquals("targetName应使用新值", "测试目标", result.targetName());
    }

    @Test
    public void testMerge_WhenBothHavePartialNulls_ShouldMergeCorrectly() {
        AuditTarget target = new AuditTarget("T001", null);
        AuditTarget newer = new AuditTarget(null, "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应使用新值", "新目标", result.targetName());
    }

    @Test
    public void testMerge_ShouldNotMutateOriginal() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", "新目标");

        target.merge(newer);

        Assert.assertEquals("原目标targetId不应变化", "T001", target.targetId());
        Assert.assertEquals("原目标targetName不应变化", "测试目标", target.targetName());
    }

    // ==================== Record 特性测试 ====================

    @Test
    public void testEquals_WithSameValues() {
        AuditTarget t1 = new AuditTarget("T001", "测试");
        AuditTarget t2 = new AuditTarget("T001", "测试");

        Assert.assertEquals("相同值应相等", t1, t2);
        Assert.assertEquals("相同值hashCode应相等", t1.hashCode(), t2.hashCode());
    }

    @Test
    public void testEquals_WithDifferentValues() {
        AuditTarget t1 = new AuditTarget("T001", "测试");
        AuditTarget t2 = new AuditTarget("T002", "测试");

        Assert.assertNotEquals("不同targetId应不相等", t1, t2);
    }

    @Test
    public void testEquals_WithNullBoth() {
        AuditTarget t1 = new AuditTarget(null, null);
        AuditTarget t2 = new AuditTarget(null, null);

        Assert.assertEquals("全null值应相等", t1, t2);
    }

    @Test
    public void testToString_ShouldContainFieldValues() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        String str = target.toString();
        Assert.assertTrue("toString应包含targetId", str.contains("T001"));
        Assert.assertTrue("toString应包含targetName", str.contains("测试目标"));
    }
}
