package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageReassignmentParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var json = new ObjectMapper();
        var selected =
                new ArrayList<>(List.of(new LineageDocumentSelectionParam("east:a", "hash")));
        var reassignment = new LineageReassignmentParam(selected, "ybt", "preview");
        selected.clear();
        Assert.assertEquals(1, reassignment.documents().size());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> reassignment.documents().clear());
        Assert.assertTrue(new LineageReassignmentParam(null, "ybt", null).documents().isEmpty());
        var wire = json.valueToTree(reassignment);
        Assert.assertEquals("east:a", wire.path("documents").get(0).path("datasetId").asText());
        Assert.assertEquals("ybt", wire.path("targetLine").asText());
        Assert.assertEquals("preview", wire.path("previewToken").asText());
    }
}
