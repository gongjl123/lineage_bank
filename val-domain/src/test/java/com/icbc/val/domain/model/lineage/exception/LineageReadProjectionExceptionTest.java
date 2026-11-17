package com.icbc.val.domain.model.lineage.exception;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadProjectionExceptionTest {

    @Test
    public void testConstructor_WithProjectionNotReadyMessage() {
        LineageReadProjectionException exception = new LineageReadProjectionException();

        String message = exception.getMessage();
        Assert.assertNotNull(message);
        Assert.assertTrue(message, message.contains("血缘查询投影"));
        Assert.assertTrue(message, message.contains("尚未就绪"));
        Assert.assertTrue(message, message.contains("版本不一致"));
        Assert.assertTrue(message, message.contains("同版本投影发布"));
        Assert.assertTrue(message, message.contains("重试"));
        Assert.assertNull(exception.getCause());
    }
}
