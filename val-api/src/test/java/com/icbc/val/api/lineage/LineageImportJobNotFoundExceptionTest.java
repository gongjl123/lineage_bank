package com.icbc.val.api.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageImportJobNotFoundExceptionTest {

    @Test
    public void testMessageWithMissingJob() throws Exception {
        Assert.assertEquals(
                "missing", new LineageImportJobNotFoundException("missing").getMessage());
    }
}
