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
public class WriteLeaseTest {

    @Test
    public void testLease_WithOwnerFenceAndDuration() throws Exception {
        var lease = new WriteLease("writer", 4, 120000);
        Assert.assertEquals("writer", lease.owner());
                Assert.assertEquals(4, lease.fencingToken());
                Assert.assertEquals(120000, lease.durationMillis());
    }
}
