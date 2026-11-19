package com.icbc.val.api.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageUploadExceptionTest {
    @Test
    public void testPreservesEveryUploadStatusThroughTheBusinessExceptionBase() {
        int[] statuses = {404, 409, 422, 413, 500};
        int i = 0;
        for (LineageUploadException.Status status : LineageUploadException.Status.values()) {
            LineageUploadException error = new LineageUploadException("description", status);
            Assert.assertEquals(statuses[i++], error.status());
            Assert.assertEquals(error.status(), error.getStatus());
            Assert.assertEquals("description", error.getDesc());
            Assert.assertTrue(error.getCode().startsWith("LINEAGE_"));
        }
        Assert.assertEquals(422, new LineageUploadException("invalid").status());
    }
}
