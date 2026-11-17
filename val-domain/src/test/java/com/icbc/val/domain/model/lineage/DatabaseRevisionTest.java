package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class DatabaseRevisionTest {

    @Test
    public void testIdentity_WithPublishedRevisions() throws Exception {
        var revision = new DatabaseRevision("epoch", 3, 2, 1, "publication");
        Assert.assertEquals("epoch", revision.epoch());
                Assert.assertEquals(3, revision.revision());
                Assert.assertEquals(2, revision.documentRevision());
                Assert.assertEquals(1, revision.catalogVersion());
                Assert.assertEquals("publication", revision.publicationId());
    }
}
