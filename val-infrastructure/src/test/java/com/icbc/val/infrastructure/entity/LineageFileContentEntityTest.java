package com.icbc.val.infrastructure.entity;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageFileContentEntityTest {
    @Test
    public void testContentPreservesKeyAndRawBytes() {
        byte[] bytes = {1, 2, 3};
        var row = new LineageFileContentEntity("file", bytes);
        Assert.assertEquals("file", row.storageKey());
        Assert.assertSame(bytes, row.content());
        Assert.assertEquals(row, new LineageFileContentEntity("file", bytes));
        Assert.assertNotNull(row.toString());
        Assert.assertEquals(row.hashCode(), new LineageFileContentEntity("file", bytes).hashCode());
    }
}
