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
public class LineageSharedRecordDOTest {

    @Test
    public void testConstructor_WithImmutableSharedData() throws Exception {
        var shared = new com.icbc.val.domain.model.lineage.LineageSharedRecordDO("jobs", "id", 1, Map.of("status", "queued"), 10, 20, 11);
                Assert.assertEquals("jobs", shared.kind());
                Assert.assertEquals("id", shared.id());
                Assert.assertEquals(1, shared.version());
                Assert.assertEquals("queued", shared.data().get("status"));
                Assert.assertEquals(10, shared.updatedAt());
                Assert.assertEquals(20, shared.expiresAt());
                Assert.assertEquals(11, shared.readAt());
                Assert.assertThrows(UnsupportedOperationException.class, () -> shared.data().put("status", "changed"));
    }
}
