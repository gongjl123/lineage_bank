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
    public void testUpstreamTablesJsonAndImmutableNames() {
        var names = new java.util.ArrayList<>(java.util.List.of("S.A"));
        var dto = new AssetUpstreamTablesDTO(2, names, true);
        names.clear();
        Assert.assertEquals(2, dto.matchedTableCount());
        Assert.assertEquals(java.util.List.of("S.A"), dto.upstreamTables());
        Assert.assertTrue(dto.truncated());
        Assert.assertEquals("S.A", new ObjectMapper().valueToTree(dto).get("upstreamTables").get(0).asText());
    }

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
