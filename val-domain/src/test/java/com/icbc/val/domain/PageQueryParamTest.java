package com.icbc.val.domain;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class PageQueryParamTest {
    @Test
    public void testHostContractKeepsPageNumberAndSizeAsNumericCamelCaseFields() throws Exception {
        var json = new ObjectMapper();
        var request = json.readValue("{\"begNum\":2,\"fetchNum\":50}", PageQueryParam.class);
        Assert.assertEquals(2, request.getBegNum());
        Assert.assertEquals(50, request.getFetchNum());
        Assert.assertEquals(
                json.readTree("{\"begNum\":2,\"fetchNum\":50}"), json.valueToTree(request));
    }
}
