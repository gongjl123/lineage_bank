package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageCatalogPublicationParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var publication =
                new LineageCatalogPublicationParam(Map.of("format_version", 1), "publish");
        Assert.assertEquals(
                "publish",
                new ObjectMapper().valueToTree(publication).path("previewToken").asText());
    }
}
