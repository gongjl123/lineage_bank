package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineagePageParamTest {

    @Test
    public void testOffsetWithValidInvalidAndOverflowingWindows() throws Exception {
        var page = new LineagePageParam();
        Assert.assertEquals(0, page.offset());
        page.setBegNum(2);
        page.setFetchNum(50);
        Assert.assertEquals(50, page.offset());
        page.setBegNum(0);
        Assert.assertThrows(IllegalArgumentException.class, page::offset);
        page.setBegNum(1);
        page.setFetchNum(0);
        Assert.assertThrows(IllegalArgumentException.class, page::offset);
        page.setFetchNum(501);
        Assert.assertThrows(IllegalArgumentException.class, page::offset);
        page.setBegNum(Integer.MAX_VALUE);
        page.setFetchNum(200);
        Assert.assertThrows(IllegalArgumentException.class, page::offset);
    }
}
