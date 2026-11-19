package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageBusinessGraphDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(
                LineageBusinessGraphDTO.class,
                35,
                36,
                61,
                62,
                67,
                68,
                69,
                74,
                76,
                176,
                177,
                178,
                179,
                180,
                181,
                182);
    }
}
