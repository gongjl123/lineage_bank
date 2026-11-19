package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageNodeQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageNodeQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"q\":\" value \",\"kind\":\" value \",\"namespace\":\" value \",\"status\":\" value \",\"parentId\":\" value \",\"businessTag\":\" value \",\"line\":\" value \",\"view\":\" value \"}");
    }
}
