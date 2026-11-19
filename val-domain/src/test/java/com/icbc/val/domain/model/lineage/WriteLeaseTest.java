package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class WriteLeaseTest {

    @Test
    public void testLeaseWithOwnerFenceAndDuration() throws Exception {
        var lease = new WriteLease("writer", 4, 120000);
        Assert.assertEquals("writer", lease.owner());
        Assert.assertEquals(4, lease.fencingToken());
        Assert.assertEquals(120000, lease.durationMillis());
    }
}
