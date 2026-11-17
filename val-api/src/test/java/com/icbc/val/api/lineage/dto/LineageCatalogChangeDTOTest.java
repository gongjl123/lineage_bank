package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageCatalogChangeDTOTest {

    @Test
    public void testSerialization_WithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageCatalogChangeDTO.class, 313);
    }
}
