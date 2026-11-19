package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageIssueQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageIssueQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"code\":\" value \",\"severity\":\" value \",\"q\":\" value \",\"view\":\" value \"}");
    }
}
