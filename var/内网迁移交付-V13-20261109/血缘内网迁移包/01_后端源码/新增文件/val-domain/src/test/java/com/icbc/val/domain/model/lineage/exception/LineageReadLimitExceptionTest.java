package com.icbc.val.domain.model.lineage.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.query.*;
import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageReadLimitExceptionTest {

    @Test
    public void testMessageWithExceededBudget() throws Exception {
        Assert.assertEquals(
                "budget exceeded", new LineageReadLimitException("budget exceeded").getMessage());
    }
}
