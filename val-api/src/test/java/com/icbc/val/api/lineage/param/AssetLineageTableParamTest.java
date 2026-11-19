package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageTableParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var identity = new AssetLineageTableParam("T", null, null, "", "mapped");
        Assert.assertEquals("T", identity.tableEnName());
        Assert.assertNull(identity.belongApp());
        Assert.assertNull(identity.dbSchema());
        Assert.assertEquals("", identity.nodeId());
        Assert.assertEquals("mapped", identity.view());
    }
}
