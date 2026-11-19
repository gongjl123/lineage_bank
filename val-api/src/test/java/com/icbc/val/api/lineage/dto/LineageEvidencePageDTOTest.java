package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageEvidencePageDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(
                LineageEvidencePageDTO.class,
                24,
                25,
                63,
                64,
                65,
                66,
                70,
                71,
                72,
                73,
                152,
                153,
                154,
                155,
                156,
                157,
                158,
                159,
                160,
                161);
    }
}
