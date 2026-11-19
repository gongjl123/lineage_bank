package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageMappingConnectivityDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(
                LineageMappingConnectivityDTO.class, 231, 232, 233, 234, 235);
    }
}
