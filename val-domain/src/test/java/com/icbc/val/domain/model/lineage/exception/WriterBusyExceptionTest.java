package com.icbc.val.domain.model.lineage.exception;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class WriterBusyExceptionTest {

    @Test
    public void testMessageWithWriterContention() throws Exception {
        Assert.assertNotNull(new WriterBusyException().getMessage());
    }
}
