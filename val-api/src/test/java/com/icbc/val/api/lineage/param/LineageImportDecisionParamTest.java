package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageImportDecisionParamTest {

    @Test
    public void testJsonWithReviewedValues() throws Exception {
        var json = new ObjectMapper();
        var text =
                "{\"filename\":\"a/job.json\",\"action\":\"update\",\"targetId\":\"existing\",\"expectedHash\":\"old-hash\",\"incomingHash\":\"new-hash\"}";
        var choice = json.readValue(text, LineageImportDecisionParam.class);
        Assert.assertEquals("a/job.json", choice.filename());
        Assert.assertEquals("update", choice.action());
        Assert.assertEquals("existing", choice.targetId());
        Assert.assertEquals("old-hash", choice.expectedHash());
        Assert.assertEquals("new-hash", choice.incomingHash());
        Assert.assertEquals(json.readTree(text), json.valueToTree(choice));
    }
}
