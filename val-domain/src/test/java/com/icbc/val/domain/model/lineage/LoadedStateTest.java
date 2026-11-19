package com.icbc.val.domain.model.lineage;

import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LoadedStateTest {

    @Test
    public void testConstructorWithImmutableDocuments() throws Exception {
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
