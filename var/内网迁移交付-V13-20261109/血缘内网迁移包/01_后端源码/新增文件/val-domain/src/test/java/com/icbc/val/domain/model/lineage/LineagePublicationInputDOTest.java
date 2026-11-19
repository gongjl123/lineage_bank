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
public class LineagePublicationInputDOTest {

    @Test
    public void testConstructorWithPinnedStateAndSizeCopy() throws Exception {
        var state =
                new LoadedState(
                        new DatabaseRevision("epoch", 1, 1, 0, "pub"),
                        List.of(),
                        new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty()));
        var sizes = new LinkedHashMap<String, LineagePublicationSizeDO>();
        sizes.put("doc", new LineagePublicationSizeDO(1, 20, 1, 1));
        var input = new LineagePublicationInputDO(state, sizes);
        sizes.clear();
        Assert.assertSame(state, input.state());
        Assert.assertEquals(1, input.documentSizes().size());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> input.documentSizes().clear());
    }
}
