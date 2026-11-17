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
public class LoadedStateTest {

    @Test
    public void testConstructor_WithImmutableDocuments() throws Exception {
        var revision = new DatabaseRevision("epoch", 3, 2, 1, "publication");
        var documents = new ArrayList<LineageStoredDocumentDO>();
        var catalog = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        var state = new LoadedState(revision, documents, catalog);
        Assert.assertEquals(revision, state.revision());
                Assert.assertEquals(catalog, state.catalog());
                documents.add(null);
                Assert.assertEquals(List.of(), state.documents());
                Assert.assertThrows(UnsupportedOperationException.class, () -> state.documents().add(null));
    }
}
