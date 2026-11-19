package com.icbc.val.domain.model.lineage.exception;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadVersionExceptionTest {

    @Test
    public void testMessageWithStalePublication() throws Exception {
        Assert.assertTrue(new LineageReadVersionException().getMessage().contains("版本"));
    }
}
