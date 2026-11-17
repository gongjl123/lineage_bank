package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageCatalogPreviewDTOTest {

    @Test
    public void testSerialization_WithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageCatalogPreviewDTO.class, 78, 82, 192, 193);
    }
}
