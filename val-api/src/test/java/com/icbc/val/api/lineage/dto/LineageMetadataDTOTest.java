package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageMetadataDTOTest {

    @Test
    public void testJsonWithLargeStringIdAndDirectoryCounts() throws Exception {
        var json = new ObjectMapper();
        var directory =
                json.readTree(
                        """
                        {"enabled":true,"version":7,"fingerprint":"hash","applications":{"APP":["S","Q"]},
                         "issues":[{"code":"AMBIGUOUS_TABLE","id":"9007199254740993","detail":"APP/S.T"}],
                         "tableCount":2,"columnCount":3,"unboundMappingCount":4,"legacyDocumentCount":5}
                        """);
        var dto = json.treeToValue(directory, LineageMetadataDTO.class);
        Assert.assertEquals(directory, json.readTree(json.writeValueAsBytes(dto)));
    }
}
