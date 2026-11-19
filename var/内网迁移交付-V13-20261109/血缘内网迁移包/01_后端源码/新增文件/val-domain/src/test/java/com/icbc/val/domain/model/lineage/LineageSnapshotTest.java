package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LineageSnapshotTest {
    @Test
    public void testPublicationReplacementKeepsGraphsAndProtectsDocumentCollections() {
        var raw = new LineageGraph(List.of(), List.of());
        var catalog = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        var mapped = new MappedLineageGraph(raw, catalog.mapper(), catalog.dictionary());
        var first = new DatabaseRevision("epoch", 1, 1, 1, "first");
        var documents = new HashMap<String, LineageStoredDocumentDO>();
        var snapshot = new LineageSnapshot(raw, mapped, documents, catalog, 1, first);
        documents.put("outside", null);
        Assert.assertTrue(snapshot.documents().isEmpty());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> snapshot.documents().clear());
        var second = new DatabaseRevision("epoch", 2, 1, 2, "second");
        var replacement = snapshot.withRevision(second);
        Assert.assertSame(raw, replacement.raw());
        Assert.assertSame(mapped, replacement.mapped());
        Assert.assertSame(catalog, replacement.catalog());
        Assert.assertEquals(2, replacement.catalogVersion());
        Assert.assertEquals(second, replacement.revision());
        Assert.assertEquals(first, snapshot.revision());
        var ids = new ArrayList<>(List.of("east:a"));
        var selection = new LineageDocumentIds(ids);
        ids.clear();
        Assert.assertEquals(List.of("east:a"), selection.ids());
        Assert.assertThrows(UnsupportedOperationException.class, () -> selection.ids().clear());
    }
}
