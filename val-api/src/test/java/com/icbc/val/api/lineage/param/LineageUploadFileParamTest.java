package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageUploadFileParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var json = new ObjectMapper();
        var sample = json.readTree("{\"filename\":\"a.json\",\"size\":10,\"lastModified\":123}");
        Assert.assertEquals(
                sample,
                json.readTree(
                        json.writeValueAsBytes(
                                json.treeToValue(sample, LineageUploadFileParam.class))));
    }
}
