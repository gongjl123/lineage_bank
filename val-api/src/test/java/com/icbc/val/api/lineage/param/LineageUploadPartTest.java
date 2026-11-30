package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;

public class LineageUploadPartTest {

    @Test
    public void testStoresUploadStreamAndDeclaration() throws Exception {
        var input = new ByteArrayInputStream(new byte[] {'{', '}'});
        var part = new LineageUploadPart(3, () -> input, 2);

        Assert.assertEquals(3, part.index());
        Assert.assertSame(input, part.input().open());
        Assert.assertEquals(2, part.declaredLength());
    }

    @Test
    public void testRejectsNullUploadStream() {
        Assert.assertThrows(
                NullPointerException.class, () -> new LineageUploadPart(0, null, 0));
    }
}
