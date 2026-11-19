package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageStatsDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(
                LineageStatsDTO.class, 8, 9, 93, 94, 95, 96, 97, 98, 99, 100, 101);
    }
}
