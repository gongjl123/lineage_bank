package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageDocumentQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"line\":\" value \",\"application\":\" value \",\"q\":\" value \"}");
    }
}
