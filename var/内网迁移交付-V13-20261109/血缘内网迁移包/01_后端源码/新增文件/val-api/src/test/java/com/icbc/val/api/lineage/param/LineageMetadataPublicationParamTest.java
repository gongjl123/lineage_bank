package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageMetadataPublicationParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var publication =
                new ObjectMapper()
                        .readValue(
                                "{\"previewToken\":\"review\"}",
                                LineageMetadataPublicationParam.class);
        Assert.assertEquals("review", publication.previewToken());
    }
}
