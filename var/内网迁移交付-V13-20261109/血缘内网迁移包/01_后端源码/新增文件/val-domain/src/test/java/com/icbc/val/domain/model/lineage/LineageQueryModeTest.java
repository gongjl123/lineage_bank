package com.icbc.val.domain.model.lineage;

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
public class LineageQueryModeTest {

    @Test
    public void testParse_WithSnapshotOnDemandAndInvalidValue() throws Exception {
        Assert.assertEquals(LineageQueryMode.SNAPSHOT,LineageQueryMode.parse("snapshot"));
                Assert.assertEquals(LineageQueryMode.ON_DEMAND,LineageQueryMode.parse(" ON-DEMAND "));
                Assert.assertThrows(IllegalArgumentException.class,()->LineageQueryMode.parse("auto"));
    }
}
