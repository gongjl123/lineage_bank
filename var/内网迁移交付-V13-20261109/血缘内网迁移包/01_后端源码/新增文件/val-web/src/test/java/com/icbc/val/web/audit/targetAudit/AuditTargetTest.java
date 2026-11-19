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
    public void testConstructorWithBothValues() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        Assert.assertEquals("targetId应正确", "T001", target.targetId());
        Assert.assertEquals("targetName应正确", "测试目标", target.targetName());
    }

    @Test
    public void testConstructorWithNullBoth() {
        AuditTarget target = new AuditTarget(null, null);

        Assert.assertNull("targetId应为null", target.targetId());
        Assert.assertNull("targetName应为null", target.targetName());
    }

    @Test
    public void testConstructorWithOnlyTargetId() {
        AuditTarget target = new AuditTarget("T001", null);

        Assert.assertEquals("targetId应正确", "T001", target.targetId());
        Assert.assertNull("targetName应为null", target.targetName());
    }

    @Test
    public void testConstructorWithOnlyTargetName() {
        AuditTarget target = new AuditTarget(null, "测试目标");

        Assert.assertNull("targetId应为null", target.targetId());
        Assert.assertEquals("targetName应正确", "测试目标", target.targetName());
    }

    // ==================== empty() 静态工厂测试 ====================

    @Test
    public void testEmptyShouldReturnTargetWithNullFields() {
        AuditTarget target = AuditTarget.empty();

        Assert.assertNull("empty()的targetId应为null", target.targetId());
        Assert.assertNull("empty()的targetName应为null", target.targetName());
    }

    // ==================== merge() 方法测试 ====================

    @Test
    public void testMergeWithNullNewerShouldReturnThis() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        AuditTarget result = target.merge(null);

        Assert.assertSame("merge(null)应返回this", target, result);
    }

    @Test
    public void testMergeWhenNewerBothNullShouldKeepOriginal() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget(null, null);

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应保持原值", "测试目标", result.targetName());
    }

    @Test
    public void testMergeWhenNewerHasBothShouldUseNewer() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应使用新值", "T002", result.targetId());
        Assert.assertEquals("targetName应使用新值", "新目标", result.targetName());
    }

    @Test
    public void testMergeWhenNewerHasOnlyIdShouldReplaceIdKeepName() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", null);

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应替换为新值", "T002", result.targetId());
        Assert.assertEquals("targetName应保持原值", "测试目标", result.targetName());
    }

    @Test
    public void testMergeWhenNewerHasOnlyNameShouldKeepIdReplaceName() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget(null, "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应替换为新值", "新目标", result.targetName());
    }

    @Test
    public void testMergeWhenOriginalBothNullShouldUseNewer() {
        AuditTarget target = new AuditTarget(null, null);
        AuditTarget newer = new AuditTarget("T001", "测试目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应使用新值", "T001", result.targetId());
        Assert.assertEquals("targetName应使用新值", "测试目标", result.targetName());
    }

    @Test
    public void testMergeWhenBothHavePartialNullsShouldMergeCorrectly() {
        AuditTarget target = new AuditTarget("T001", null);
        AuditTarget newer = new AuditTarget(null, "新目标");

        AuditTarget result = target.merge(newer);

        Assert.assertEquals("targetId应保持原值", "T001", result.targetId());
        Assert.assertEquals("targetName应使用新值", "新目标", result.targetName());
    }

    @Test
    public void testMergeShouldNotMutateOriginal() {
        AuditTarget target = new AuditTarget("T001", "测试目标");
        AuditTarget newer = new AuditTarget("T002", "新目标");

        target.merge(newer);

        Assert.assertEquals("原目标targetId不应变化", "T001", target.targetId());
        Assert.assertEquals("原目标targetName不应变化", "测试目标", target.targetName());
    }

    // ==================== Record 特性测试 ====================

    @Test
    public void testEqualsWithSameValues() {
        AuditTarget t1 = new AuditTarget("T001", "测试");
        AuditTarget t2 = new AuditTarget("T001", "测试");

        Assert.assertEquals("相同值应相等", t1, t2);
        Assert.assertEquals("相同值hashCode应相等", t1.hashCode(), t2.hashCode());
    }

    @Test
    public void testEqualsWithDifferentValues() {
        AuditTarget t1 = new AuditTarget("T001", "测试");
        AuditTarget t2 = new AuditTarget("T002", "测试");

        Assert.assertNotEquals("不同targetId应不相等", t1, t2);
    }

    @Test
    public void testEqualsWithNullBoth() {
        AuditTarget t1 = new AuditTarget(null, null);
        AuditTarget t2 = new AuditTarget(null, null);

        Assert.assertEquals("全null值应相等", t1, t2);
    }

    @Test
    public void testToStringShouldContainFieldValues() {
        AuditTarget target = new AuditTarget("T001", "测试目标");

        String str = target.toString();
        Assert.assertTrue("toString应包含targetId", str.contains("T001"));
        Assert.assertTrue("toString应包含targetName", str.contains("测试目标"));
    }
}
