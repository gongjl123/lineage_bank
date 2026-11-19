package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentSelectionParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var selection = new LineageDocumentSelectionParam("east:a", "hash");
        Assert.assertEquals("east:a", selection.datasetId());
        Assert.assertEquals("hash", selection.hash());
    }
}
