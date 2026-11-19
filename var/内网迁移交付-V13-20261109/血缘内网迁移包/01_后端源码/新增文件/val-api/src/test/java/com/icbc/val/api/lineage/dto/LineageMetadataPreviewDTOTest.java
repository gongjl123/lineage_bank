package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageMetadataPreviewDTOTest {

    @Test
    public void testJsonWithReviewedDirectory() throws Exception {
        var json = new ObjectMapper();
        var directory =
                json.readTree(
                        """
                        {"enabled":true,"version":7,"fingerprint":"hash","applications":{"APP":["S","Q"]},
                         "issues":[{"code":"AMBIGUOUS_TABLE","id":"9007199254740993","detail":"APP/S.T"}],
                         "tableCount":2,"columnCount":3,"unboundMappingCount":4,"legacyDocumentCount":5}
                        """);
        var dto = json.treeToValue(directory, LineageMetadataDTO.class);
        var preview = new LineageMetadataPreviewDTO("review", true, dto, dto, Map.of());
        var wire = json.readTree(json.writeValueAsBytes(preview));
        Assert.assertEquals("review", wire.path("previewToken").asText());
        Assert.assertTrue(wire.path("changed").asBoolean());
        Assert.assertEquals(directory, wire.path("current"));
        Assert.assertEquals(directory, wire.path("proposed"));
    }
}
