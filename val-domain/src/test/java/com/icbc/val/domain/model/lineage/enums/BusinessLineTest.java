package com.icbc.val.domain.model.lineage.enums;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class BusinessLineTest {

    @Test
    public void testFromWithDefaultAndExplicitLine() throws Exception {
        Assert.assertEquals(BusinessLine.EAST, BusinessLine.from(null));
        Assert.assertEquals(BusinessLine.EAST, BusinessLine.from(" "));
        Assert.assertEquals(BusinessLine.YBT, BusinessLine.from("ybt"));
        Assert.assertEquals("standard", BusinessLine.STANDARD.code());
    }
}
