package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageUploadManifestParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var json = new ObjectMapper();
        var upload =
                json.readValue(
                        "{\"documents\":[{\"filename\":\"a.json\",\"size\":10,\"lastModified\":123}]}",
                        LineageUploadManifestParam.class);
        Assert.assertEquals("a.json", upload.documents().get(0).filename());
        Assert.assertEquals(123, upload.documents().get(0).lastModified());
        Assert.assertEquals(10, upload.documents().get(0).size());
        Assert.assertThrows(UnsupportedOperationException.class, () -> upload.documents().clear());
        Assert.assertTrue(new LineageUploadManifestParam(null).documents().isEmpty());
        var sample =
                json.readTree(
                        "{\"documents\":[{\"filename\":\"x.json\",\"size\":12,\"lastModified\":0}],\"application\":\"APP\",\"schema\":\"S\",\"catalogVersion\":7}");
        Assert.assertEquals(
                sample,
                json.readTree(
                        json.writeValueAsBytes(
                                json.treeToValue(sample, LineageUploadManifestParam.class))));
    }
}
