package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class DatabaseRevisionTest {

    @Test
    public void testIdentityWithPublishedRevisions() throws Exception {
        var revision = new DatabaseRevision("epoch", 3, 2, 1, "publication");
        Assert.assertEquals("epoch", revision.epoch());
        Assert.assertEquals(3, revision.revision());
        Assert.assertEquals(2, revision.documentRevision());
        Assert.assertEquals(1, revision.catalogVersion());
        Assert.assertEquals("publication", revision.publicationId());
    }
}
