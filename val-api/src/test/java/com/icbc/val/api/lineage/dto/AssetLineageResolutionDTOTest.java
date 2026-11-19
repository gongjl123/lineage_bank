package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageResolutionDTOTest {

    @Test
    public void testJsonWithResolvedApplicationAndView() throws Exception {
        var wire = new ObjectMapper().valueToTree(AssetDtoFixture.resolution());
        Assert.assertEquals("APP", wire.path("belongApp").asText());
        Assert.assertEquals("mapped", wire.path("lineageView").asText());
    }
}
