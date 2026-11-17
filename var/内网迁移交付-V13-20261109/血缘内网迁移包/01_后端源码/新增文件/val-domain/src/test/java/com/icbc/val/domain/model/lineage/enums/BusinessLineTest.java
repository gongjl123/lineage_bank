package com.icbc.val.domain.model.lineage.enums;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class BusinessLineTest {

    @Test
    public void testFrom_WithDefaultAndExplicitLine() throws Exception {
        Assert.assertEquals(BusinessLine.EAST, BusinessLine.from(null));
                Assert.assertEquals(BusinessLine.EAST, BusinessLine.from(" "));
                Assert.assertEquals(BusinessLine.YBT, BusinessLine.from("ybt"));
                Assert.assertEquals("standard", BusinessLine.STANDARD.code());
    }
}
