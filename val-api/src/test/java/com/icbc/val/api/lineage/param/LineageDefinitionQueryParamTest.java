package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDefinitionQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageDefinitionQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"id\":\" value \",\"q\":\" value \",\"view\":\" value \"}");
    }
}
