package com.icbc.val.domain.model.lineage.exception;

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
public class WriterBusyExceptionTest {

    @Test
    public void testMessage_WithWriterContention() throws Exception {
        Assert.assertNotNull(new WriterBusyException().getMessage());
    }
}
