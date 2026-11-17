package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageBusinessEvidenceDTOTest {

    @Test
    public void testSerialization_WithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageBusinessEvidenceDTO.class, 38, 184);
    }
}
