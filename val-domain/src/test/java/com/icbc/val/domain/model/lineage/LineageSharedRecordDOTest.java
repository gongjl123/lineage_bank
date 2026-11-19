package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class LineageSharedRecordDOTest {

    @Test
    public void testConstructorWithImmutableSharedData() throws Exception {
        var shared =
                new LineageSharedRecordDO(
                        "jobs", "id", 1, Map.of("status", "queued"), 10, 20, 11);
        Assert.assertEquals("jobs", shared.kind());
        Assert.assertEquals("id", shared.id());
        Assert.assertEquals(1, shared.version());
        Assert.assertEquals("queued", shared.data().get("status"));
        Assert.assertEquals(10, shared.updatedAt());
        Assert.assertEquals(20, shared.expiresAt());
        Assert.assertEquals(11, shared.readAt());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> shared.data().put("status", "changed"));
    }
}
