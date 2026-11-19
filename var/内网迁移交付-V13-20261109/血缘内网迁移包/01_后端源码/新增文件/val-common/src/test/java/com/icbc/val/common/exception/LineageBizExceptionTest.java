package com.icbc.val.common.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;

import org.junit.Test;
import com.icbc.val.common.PlainResult;

@RunWith(MockitoJUnitRunner.class)
public class LineageBizExceptionTest {

    @Test
    public void testBusinessCodesUseTheExistingHostExceptionAndErrorCodeContract() {
        for (LineageErrorCode code : LineageErrorCode.values()) {
            LineageBizException error = new LineageBizException(code);
            Assert.assertTrue(error instanceof com.icbc.val.common.exception.BizException);
            Assert.assertEquals(code.getCode(), PlainResult.buildFailResult(code).getCode());
            Assert.assertEquals(
                    code.getDesc() + " detail",
                    PlainResult.buildFailResult(code, " detail").getMsg());
            Assert.assertEquals("LINEAGE_" + code.name(), error.getCode());
            Assert.assertEquals(code.getDesc(), error.getDesc());
            Assert.assertEquals(code.getStatus(), error.getStatus());
            Assert.assertTrue(error.getStatus() >= 400 && error.getStatus() <= 599);
            Assert.assertEquals(
                    "explanation", new LineageBizException(code, "explanation").getDesc());
            Assert.assertEquals(code.getDesc(), new LineageBizException(code, " ").getDesc());
            Assert.assertEquals(code.getDesc(), new LineageBizException(code, null).getDesc());
        }
        var hostCode = com.icbc.val.common.error.CommonErrorCode.SYSTEM_ERROR;
        var hostError = new com.icbc.val.common.exception.BizException(hostCode);
        Assert.assertEquals(hostCode.getCode(), hostError.getCode());
        Assert.assertEquals(hostCode.getDesc(), hostError.getDesc());
    }
}
