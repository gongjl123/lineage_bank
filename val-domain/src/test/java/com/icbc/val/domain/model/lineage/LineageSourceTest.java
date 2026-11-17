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
public class LineageSourceTest {

    @Test
    public void testFactory_WithColumnAndConstant() throws Exception {
        Assert.assertEquals(SourceKind.COLUMN, LineageSource.column("S.T::C", "p").kind());
                Assert.assertEquals(SourceKind.CONSTANT, LineageSource.constant("1", "p").kind());
    }
}
