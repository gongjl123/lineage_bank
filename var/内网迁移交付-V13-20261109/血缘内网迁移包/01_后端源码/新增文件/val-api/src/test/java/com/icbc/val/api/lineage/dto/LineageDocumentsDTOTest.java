package com.icbc.val.api.lineage.dto;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentsDTOTest {

    @Test
    public void testSerializationWithPublishedResponseSamples() throws Exception {
        DtoContractFixture.assertExamples(
                LineageDocumentsDTO.class,
                29,
                30,
                51,
                52,
                53,
                54,
                56,
                165,
                166,
                167,
                168,
                169,
                170,
                171);
    }
}
