package com.icbc.val.domain.model.lineage.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadVersionExceptionTest {

    @Test
    public void testMessage_WithStalePublication() throws Exception {
        Assert.assertTrue(new LineageReadVersionException().getMessage().contains("版本"));
    }
}
