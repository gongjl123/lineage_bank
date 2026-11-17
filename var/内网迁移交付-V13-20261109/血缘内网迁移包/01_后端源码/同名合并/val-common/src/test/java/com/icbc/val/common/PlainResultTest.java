package com.icbc.val.common;

import org.junit.Test;
import com.icbc.val.common.error.CommonErrorCode;
import com.icbc.val.common.exception.BizException;
import com.icbc.val.common.success.CommonSuccCode;
import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

/**
 * PlainResult 测试类
 */
@RunWith(MockitoJUnitRunner.class)
public class PlainResultTest {

    /**
     * 测试构造函数
     */
    @Test
    public void testConstructor() {
        PlainResult result2= new PlainResult<>();
        String code = "00000";
        String msg = "成功";
        String result = "test data";
        
        PlainResult<String> plainResult = new PlainResult<>(code, msg, result);
        
        Assert.assertEquals("状态码应该匹配", code, plainResult.getCode());
        Assert.assertEquals("消息应该匹配", msg, plainResult.getMsg());
        Assert.assertEquals("结果应该匹配", result, plainResult.getResult());
    }

    /**
     * 测试构造函数 - null结果
     */
    @Test
    public void testConstructorWithNullResult() {
        String code = "00000";
        String msg = "成功";
        
        PlainResult<String> plainResult = new PlainResult<>(code, msg, null);
        
        Assert.assertEquals("状态码应该匹配", code, plainResult.getCode());
        Assert.assertEquals("消息应该匹配", msg, plainResult.getMsg());
        Assert.assertNull("结果应该为null", plainResult.getResult());
    }

    /**
     * 测试Getter和Setter - code
     */
    @Test
    public void testCodeGetterSetter() {
        PlainResult<String> plainResult = new PlainResult<>(CommonSuccCode.SUCCESS_CODE, "成功", "data");
        
        Assert.assertEquals("初始code应该正确", CommonSuccCode.SUCCESS_CODE, plainResult.getCode());
        
        plainResult.setCode("99999");
        Assert.assertEquals("设置后的code应该正确", "99999", plainResult.getCode());
    }

    /**
     * 测试Getter和Setter - msg
     */
    @Test
    public void testMsgGetterSetter() {
        PlainResult<String> plainResult = new PlainResult<>(CommonSuccCode.SUCCESS_CODE, "成功", "data");
        
        Assert.assertEquals("初始msg应该正确", "成功", plainResult.getMsg());
        
        plainResult.setMsg("更新后的消息");
        Assert.assertEquals("设置后的msg应该正确", "更新后的消息", plainResult.getMsg());
    }

    /**
     * 测试Getter和Setter - result
     */
    @Test
    public void testResultGetterSetter() {
        PlainResult<String> plainResult = new PlainResult<>(CommonSuccCode.SUCCESS_CODE, "成功", null);
        
        Assert.assertNull("初始result应该为null", plainResult.getResult());
        
        String newData = "new data";
        plainResult.setResult(newData);
        Assert.assertEquals("设置后的result应该正确", newData, plainResult.getResult());
    }

    /**
     * 测试buildSuccessResult - 仅消息
     */
    @Test
    public void testBuildSuccessResultWithMsg() {
        String msg = "操作成功";
        
        PlainResult<String> result = PlainResult.buildSuccessResult(msg);
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该匹配", msg, result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildSuccessResult - 消息和数据
     */
    @Test
    public void testBuildSuccessResultWithMsgAndData() {
        String msg = "查询成功";
        String data = "query result";
        
        PlainResult<String> result = PlainResult.buildSuccessResult(msg, data);
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该匹配", msg, result.getMsg());
        Assert.assertEquals("数据应该匹配", data, result.getResult());
    }

    /**
     * 测试buildSuccessResult - 成功码
     */
    @Test
    public void testBuildSuccessResultWithSuccessCode() {
        PlainResult<Object> result = PlainResult.buildSuccessResult(CommonSuccCode.COMMON_SUCCESS);
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该成功", CommonSuccCode.COMMON_SUCCESS.getDesc(), result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildSuccessResult - 成功码和数据
     */
    @Test
    public void testBuildSuccessResultWithSuccessCodeAndData() {
        String data = "test data";
        PlainResult<String> result = PlainResult.buildSuccessResult(CommonSuccCode.COMMON_SUCCESS, data);
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该成功", CommonSuccCode.COMMON_SUCCESS.getDesc(), result.getMsg());
        Assert.assertEquals("数据应该匹配", data, result.getResult());
    }

    /**
     * 测试buildFailResult - BizException
     */
    @Test
    public void testBuildFailResultWithBizException() {
        BizException bizException = new BizException(CommonErrorCode.DEFAULT_ERROR_CODE, "业务异常");
        
        PlainResult<Object> result = PlainResult.buildFailResult(bizException);
        
        Assert.assertEquals("状态码应该异常", CommonErrorCode.DEFAULT_ERROR_CODE, result.getCode());
        Assert.assertEquals("消息应该异常", "业务异常", result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildFailResult - BizException和附加描述
     */
    @Test
    public void testBuildFailResultWithBizExceptionAndDesc() {
        BizException bizException = new BizException(CommonErrorCode.DEFAULT_ERROR_CODE, "业务异常");
        String appendDesc = " [附加信息]";
        
        PlainResult<Object> result = PlainResult.buildFailResult(bizException, appendDesc);
        
        Assert.assertEquals("状态码应该异常", CommonErrorCode.DEFAULT_ERROR_CODE, result.getCode());
        Assert.assertEquals("消息应该包含附加信息", "业务异常 [附加信息]", result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildFailResult - 消息字符串（已废弃）
     */
    @Test
    public void testBuildFailResultWithMsg() {
        String msg = "系统错误";
        
        @SuppressWarnings("deprecation")
        PlainResult<Object> result = PlainResult.buildFailResult(msg);
        
        Assert.assertEquals("状态码应该为默认错误", CommonErrorCode.DEFAULT_ERROR_CODE, result.getCode());
        Assert.assertEquals("消息应该匹配", msg, result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildFailResult - IErrorCode
     */
    @Test
    public void testBuildFailResultWithIErrorCode() {
        PlainResult<Object> result = PlainResult.buildFailResult(CommonErrorCode.DEFAULT_ERROR_CODE);
        
        Assert.assertEquals("状态码应该为默认错误", CommonErrorCode.DEFAULT_ERROR_CODE, result.getCode());
        Assert.assertEquals("消息应该为默认错误消息", CommonErrorCode.DEFAULT_ERROR_CODE, result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试buildFailResult - IErrorCode和附加描述
     */
    @Test
    public void testBuildFailResultWithIErrorCodeAndDesc() {
        // CommonErrorCode是枚举，buildFailResult(IErrorCode, String)方法不存在
        // 测试使用BizException实现相同功能
        BizException bizException = new BizException(CommonErrorCode.DEFAULT_ERROR_CODE, "测试错误");
        String appendDesc = " [详细错误信息]";
        PlainResult<Object> result = PlainResult.buildFailResult(bizException, appendDesc);
        
        Assert.assertEquals("状态码应该为默认错误", CommonErrorCode.DEFAULT_ERROR_CODE, result.getCode());
        Assert.assertEquals("消息应该包含附加信息", "测试错误" + appendDesc, result.getMsg());
        Assert.assertNull("结果应该为null", result.getResult());
    }

    /**
     * 测试不同数据类型封装
     */
    @Test
    public void testDifferentDataTypes() {
        // 测试String类型
        PlainResult<String> stringResult = PlainResult.buildSuccessResult("test message", "string data");
        Assert.assertEquals("String数据应该匹配", "string data", stringResult.getResult());
        
        // 测试Integer类型
        PlainResult<Integer> intResult = PlainResult.buildSuccessResult("test message", 123);
        Assert.assertEquals("Integer数据应该匹配", Integer.valueOf(123), intResult.getResult());
        
        // 测试Long类型
        PlainResult<Long> longResult = PlainResult.buildSuccessResult("test message", 456L);
        Assert.assertEquals("Long数据应该匹配", Long.valueOf(456L), longResult.getResult());
        
        // 测试自定义对象
        TestObject testObj = new TestObject(1L, "test");
        PlainResult<TestObject> objResult = PlainResult.buildSuccessResult("test message", testObj);
        Assert.assertNotNull("对象不应该为null", objResult.getResult());
        Assert.assertEquals("对象ID应该匹配", Long.valueOf(1L), objResult.getResult().getId());
    }

    /**
     * 测试列表数据封装
     */
    @Test
    public void testListData() {
        java.util.List<String> dataList = java.util.Arrays.asList("item1", "item2", "item3");
        
        PlainResult<java.util.List<String>> result = PlainResult.buildSuccessResult("列表查询", dataList);
        
        Assert.assertNotNull("结果不应该为null", result.getResult());
        Assert.assertEquals("列表大小应该为3", 3, result.getResult().size());
        Assert.assertEquals("第一个元素应该匹配", "item1", result.getResult().get(0));
    }

    /**
     * 测试空字符串
     */
    @Test
    public void testEmptyString() {
        PlainResult<String> result = PlainResult.buildSuccessResult("", "");
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该为空", "", result.getMsg());
        Assert.assertEquals("结果应该为空", "", result.getResult());
    }

    /**
     * 测试特殊字符
     */
    @Test
    public void testSpecialCharacters() {
        String specialMsg = "特殊字符测试 @#$%^&*()";
        String specialData = "数据包含 <script>alert('xss')</script>";
        
        PlainResult<String> result = PlainResult.buildSuccessResult(specialMsg, specialData);
        
        Assert.assertEquals("消息应该包含特殊字符", specialMsg, result.getMsg());
        Assert.assertEquals("数据应该包含特殊字符", specialData, result.getResult());
    }

    /**
     * 测试中文数据
     */
    @Test
    public void testChineseData() {
        String chineseMsg = "操作成功";
        String chineseData = "测试中文数据";
        
        PlainResult<String> result = PlainResult.buildSuccessResult(chineseMsg, chineseData);
        
        Assert.assertEquals("消息应该包含中文", chineseMsg, result.getMsg());
        Assert.assertEquals("数据应该包含中文", chineseData, result.getResult());
    }

    /**
     * 测试多次构建成功结果
     */
    @Test
    public void testMultipleBuildSuccessResults() {
        PlainResult<String> result1 = PlainResult.buildSuccessResult("消息1", "数据1");
        PlainResult<String> result2 = PlainResult.buildSuccessResult("消息2", "数据2");
        PlainResult<String> result3 = PlainResult.buildSuccessResult("消息3", "数据3");
        
        Assert.assertEquals("第一个结果消息应该正确", "消息1", result1.getMsg());
        Assert.assertEquals("第二个结果消息应该正确", "消息2", result2.getMsg());
        Assert.assertEquals("第三个结果消息应该正确", "消息3", result3.getMsg());
        
        Assert.assertEquals("第一个结果数据应该正确", "数据1", result1.getResult());
        Assert.assertEquals("第二个结果数据应该正确", "数据2", result2.getResult());
        Assert.assertEquals("第三个结果数据应该正确", "数据3", result3.getResult());
    }

    /**
     * 测试多次构建失败结果
     */
    @Test
    public void testMultipleBuildFailResults() {
        BizException exception1 = new BizException(CommonErrorCode.DEFAULT_ERROR_CODE, "错误1");
        BizException exception2 = new BizException(CommonErrorCode.DEFAULT_ERROR_CODE, "错误2");
        
        PlainResult<Object> result1 = PlainResult.buildFailResult(exception1);
        PlainResult<Object> result2 = PlainResult.buildFailResult(exception2);
        
        Assert.assertEquals("第一个结果消息应该正确", "错误1", result1.getMsg());
        Assert.assertEquals("第二个结果消息应该正确", "错误2", result2.getMsg());
    }

    /**
     * 测试结果修改
     */
    @Test
    public void testResultModification() {
        PlainResult<String> result = PlainResult.buildSuccessResult("初始消息", "初始数据");
        
        // 修改code
        result.setCode("99999");
        Assert.assertEquals("code修改后应该正确", "99999", result.getCode());
        
        // 修改msg
        result.setMsg("修改后的消息");
        Assert.assertEquals("msg修改后应该正确", "修改后的消息", result.getMsg());
        
        // 修改result
        result.setResult("修改后的数据");
        Assert.assertEquals("result修改后应该正确", "修改后的数据", result.getResult());
    }

    /**
     * 测试成功码常量
     */
    @Test
    public void testSuccessCodeConstant() {
        // 验证ISuccessCode.SUCCESS_CODE常量
        Assert.assertEquals("成功码应该是0", "0", com.icbc.val.common.success.ISuccessCode.SUCCESS_CODE);
    }

    /**
     * 测试null数据封装
     */
    @Test
    public void testNullData() {
        PlainResult<String> result = PlainResult.buildSuccessResult("包含null数据", null);
        
        Assert.assertEquals("状态码应该成功", CommonSuccCode.COMMON_SUCCESS.getCode(), result.getCode());
        Assert.assertEquals("消息应该正确", "包含null数据", result.getMsg());
        Assert.assertNull("数据应该为null", result.getResult());
    }

    /**
     * 测试复杂对象
     */
    @Test
    public void testComplexObject() {
        ComplexObject complexObj = new ComplexObject();
        complexObj.setId(1L);
        complexObj.setName("复杂对象");
        complexObj.setValue(999);
        
        PlainResult<ComplexObject> result = PlainResult.buildSuccessResult("复杂对象测试", complexObj);
        
        Assert.assertNotNull("结果不应该为null", result.getResult());
        Assert.assertEquals("ID应该匹配", Long.valueOf(1L), result.getResult().getId());
        Assert.assertEquals("名称应该匹配", "复杂对象", result.getResult().getName());
        Assert.assertEquals("值应该匹配", Integer.valueOf(999), result.getResult().getValue());
    }

    /**
     * 测试状态码枚举
     */
    @Test
    public void testSuccessCode() {
        PlainResult<Object> result = PlainResult.buildSuccessResult(CommonSuccCode.COMMON_SUCCESS);
        
        Assert.assertNotNull("结果不应该为null", result);
        Assert.assertNotNull("状态码不应该为null", result.getCode());
        Assert.assertNotNull("消息不应该为null", result.getMsg());
    }

    /**
     * 辅助测试类 - 测试对象
     */
    private static class TestObject {
        private Long id;
        private String name;

        public TestObject(Long id, String name) {
            this.id = id;
            this.name = name;
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    /**
     * 辅助测试类 - 复杂对象
     */
    private static class ComplexObject {
        private Long id;
        private String name;
        private Integer value;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Integer getValue() {
            return value;
        }

        public void setValue(Integer value) {
            this.value = value;
        }
    }

    @Test public void testResult_WithHostFieldNamesAndSuccessCode() {
        PlainResult<String> ok = PlainResult.buildSuccessResult("success", "data");
        Assert.assertEquals("0", ok.getCode()); Assert.assertEquals("success", ok.getMsg()); Assert.assertEquals("data", ok.getResult());
        PlainResult<Object> failure = new PlainResult<>("ERR", "failed", null);
        Assert.assertEquals("ERR", failure.getCode()); Assert.assertEquals("failed", failure.getMsg()); Assert.assertNull(failure.getResult());
    }
}
