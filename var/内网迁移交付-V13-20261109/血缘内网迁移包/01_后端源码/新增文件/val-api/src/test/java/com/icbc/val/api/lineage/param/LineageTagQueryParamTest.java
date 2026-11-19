package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageTagQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageTagQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"q\":\" value \",\"id\":\" value \",\"view\":\" value \"}");
    }
}
