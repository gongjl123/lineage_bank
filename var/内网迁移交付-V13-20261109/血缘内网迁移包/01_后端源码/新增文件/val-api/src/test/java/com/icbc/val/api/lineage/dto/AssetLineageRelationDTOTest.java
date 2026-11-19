package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class AssetLineageRelationDTOTest {

    @Test
    public void testJsonWithDirectRelation() throws Exception {
        var json = new ObjectMapper();
        var relation = new AssetLineageRelationDTO(AssetDtoFixture.table(), "upstream");
        Assert.assertEquals(
                json.valueToTree(relation),
                json.valueToTree(
                        json.readValue(
                                json.writeValueAsBytes(relation), AssetLineageRelationDTO.class)));
    }
}
