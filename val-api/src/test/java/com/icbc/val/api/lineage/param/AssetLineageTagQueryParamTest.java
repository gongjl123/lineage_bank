package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageTagQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                AssetLineageTagQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"tableEnName\":\" value \",\"belongApp\":\" value \",\"dbSchema\":\" value \",\"nodeId\":\" value \",\"view\":\" value \",\"fieldName\":\" value \",\"q\":\" value \"}");
    }
}
