package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryModeTest {

    @Test
    public void testParseWithSnapshotOnDemandAndInvalidValue() throws Exception {
        Assert.assertEquals(LineageQueryMode.SNAPSHOT, LineageQueryMode.parse("snapshot"));
        Assert.assertEquals(LineageQueryMode.ON_DEMAND, LineageQueryMode.parse(" ON-DEMAND "));
        Assert.assertThrows(IllegalArgumentException.class, () -> LineageQueryMode.parse("auto"));
    }
}
