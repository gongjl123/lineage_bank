package com.icbc.val.api.lineage.param;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageEvidenceQueryParamTest {

    @Test
    public void testBindingWithCamelCaseAndOptionalText() throws Exception {
        PageParamFixture.assertBinding(
                LineageEvidenceQueryParam.class,
                "{\"begNum\":3,\"fetchNum\":7,\"id\":\" value \",\"source\":\" value \",\"target\":\" value \",\"q\":\" value \",\"businessTag\":\" value \",\"businessRoot\":\" value \",\"view\":\" value \",\"scopeMode\":\" value \"}");
    }
}
