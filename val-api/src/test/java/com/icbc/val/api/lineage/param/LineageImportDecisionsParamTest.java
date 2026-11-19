package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageImportDecisionsParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var json = new ObjectMapper();
        var choice =
                new LineageImportDecisionParam(
                        "a/job.json", "update", "existing", "old-hash", "new-hash");
        var request = new LineageImportDecisionsParam(List.of(choice));
        var restored =
                json.readValue(json.writeValueAsBytes(request), LineageImportDecisionsParam.class);
        Assert.assertEquals(choice, restored.decisions().get(0));
        Assert.assertEquals(json.valueToTree(request), json.valueToTree(restored));
    }
}
