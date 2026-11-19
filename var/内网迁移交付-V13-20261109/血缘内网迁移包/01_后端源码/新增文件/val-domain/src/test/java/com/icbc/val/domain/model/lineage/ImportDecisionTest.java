package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class ImportDecisionTest {
    @Test
    public void testRetainsReviewedIdentityAndContentBindings() {
        ImportDecision decision =
                new ImportDecision("update", "document-id", "stored-hash", "incoming-hash");
        ImportFile file =
                new ImportFile(BusinessLine.YBT, "source/job.json", "{}", null, null, decision);
        Assert.assertSame(decision, file.decision());
        Assert.assertEquals("update", file.decision().action());
        Assert.assertEquals("document-id", file.decision().targetId());
        Assert.assertEquals("stored-hash", file.decision().expectedHash());
        Assert.assertEquals("incoming-hash", file.decision().incomingHash());
        Assert.assertNull(new ImportFile(BusinessLine.YBT, "old.json", "{}").decision());
    }

    @Test
    public void testMissingChoiceRequestsReviewAndUnsupportedChoicesAreRejected() {
        Assert.assertEquals("review", new ImportDecision(null, null, null, null).action());
        Assert.assertEquals("review", new ImportDecision(" ", null, null, null).action());
        for (String action : java.util.List.of("add", "skip", "update", "review")) {
            Assert.assertEquals(action, new ImportDecision(action, null, null, null).action());
        }
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new ImportDecision("overwrite-all", null, null, null));
    }
}
