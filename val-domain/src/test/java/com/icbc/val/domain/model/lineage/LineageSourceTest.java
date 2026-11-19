package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.enums.SourceKind;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class LineageSourceTest {

    @Test
    public void testFactoryWithColumnAndConstant() throws Exception {
        Assert.assertEquals(SourceKind.COLUMN, LineageSource.column("S.T::C", "p").kind());
        Assert.assertEquals(SourceKind.CONSTANT, LineageSource.constant("1", "p").kind());
    }
}
