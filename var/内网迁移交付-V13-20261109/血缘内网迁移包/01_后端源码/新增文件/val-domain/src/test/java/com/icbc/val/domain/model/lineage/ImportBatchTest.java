package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;
import java.time.Instant;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class ImportBatchTest {

    @Test
    public void testSummary_WithCommittedBatch() throws Exception {
        ImportBatch batch = new ImportBatch("batch", 1, 0, 1, 3, Instant.EPOCH);
        Assert.assertEquals(1, batch.changed());
                Assert.assertEquals("batch", batch.id());
                Assert.assertEquals(0, batch.unchanged());
                Assert.assertEquals(1, batch.inputCount());
                Assert.assertEquals(3, batch.elapsedMillis());
                Assert.assertEquals(Instant.EPOCH, batch.createdAt());
    }
}
