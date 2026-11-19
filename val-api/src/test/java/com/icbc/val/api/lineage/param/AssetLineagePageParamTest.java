package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineagePageParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                AssetLineagePageParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"tableEnName\":\" value \",\"belongApp\":\" value \",\"dbSchema\":\" value \",\"nodeId\":\" value \",\"view\":\" value \"}");
    }

    @Test
    public void testBindingWithAssetIdentityDefaults() throws Exception {
        var json = new ObjectMapper();
        var page =
                json.readValue(
                        "{\"begNum\":2,\"fetchNum\":50,\"tableEnName\":\" ORG \",\"belongApp\":null,\"dbSchema\":\" \"}",
                        AssetLineagePageParam.class);
        Assert.assertEquals(50, page.offset());
        Assert.assertEquals("ORG", page.getTableEnName());
        Assert.assertEquals("", page.getBelongApp());
        Assert.assertEquals("", page.getDbSchema());
        Assert.assertEquals("mapped", page.getView());
        Assert.assertEquals("", page.getNodeId());
    }
}
