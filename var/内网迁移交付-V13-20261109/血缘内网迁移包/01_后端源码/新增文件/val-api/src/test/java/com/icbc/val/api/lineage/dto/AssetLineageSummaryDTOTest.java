package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageSummaryDTOTest {

    @Test
    public void testJsonWithTableWithoutRelations() throws Exception {
        var wire = new ObjectMapper().valueToTree(AssetDtoFixture.summary());
        Assert.assertFalse(wire.path("hasLineage").asBoolean());
        Assert.assertEquals(1, wire.path("fieldCount").asInt());
    }
}
