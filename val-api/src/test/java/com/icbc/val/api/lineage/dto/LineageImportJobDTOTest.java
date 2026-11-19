package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageImportJobDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageImportJobDTO.class, 43, 46, 85, 185);
    }

    @Test
    public void testJsonWithJobId() throws Exception {
        var json = new ObjectMapper();
        Assert.assertEquals(
                json.readTree("{\"id\":\"job-1\"}"),
                json.valueToTree(new LineageImportJobDTO("job-1")));
    }
}
