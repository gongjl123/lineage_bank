package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageResultDTOTest {

    @Test
    public void testJsonWithPresentAndAbsentSummary() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules();
        var value =
                new AssetLineageResultDTO<>(
                        AssetDtoFixture.resolution(), AssetDtoFixture.summary());
        var decoded =
                json.readValue(
                        json.writeValueAsBytes(value),
                        new TypeReference<AssetLineageResultDTO<AssetLineageSummaryDTO>>() {});
        Assert.assertEquals(json.valueToTree(value), json.valueToTree(decoded));
        Assert.assertFalse(
                json.valueToTree(new AssetLineageResultDTO<>(AssetDtoFixture.resolution(), null))
                        .has("data"));
    }
}
