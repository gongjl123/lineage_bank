package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageJobStatusDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageJobStatusDTO.class, 44, 86, 186, 187, 188);
    }
}
