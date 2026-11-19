package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageCatalogPreviewDiffNamesDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(LineageCatalogPreviewDiffNamesDTO.class, 312);
    }
}
