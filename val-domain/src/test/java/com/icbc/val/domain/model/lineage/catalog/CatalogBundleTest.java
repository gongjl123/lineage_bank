package com.icbc.val.domain.model.lineage.catalog;

import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class CatalogBundleTest {
    @Test
    public void testMergesByBusinessKeyRetainsOmissionsAndRejectsAmbiguousChanges() {
        CatalogBundle empty = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        Map<String, Object> field =
                Map.of(
                        "source_type",
                        "east",
                        "table_name_en",
                        "ACCOUNT",
                        "table_name_cn",
                        "账户",
                        "field_name_en",
                        "ID",
                        "field_name_cn",
                        "编号",
                        "source_file",
                        "original.xlsx",
                        "source_locations",
                        List.of("A2"));
        Map<String, Object> patch =
                Map.of(
                        "format_version",
                        1,
                        "names",
                        List.of(field),
                        "mappings",
                        List.of(
                                Map.of(
                                        "source",
                                        "s.a",
                                        "target",
                                        "bus.b",
                                        "sheets",
                                        List.of("one"))));
        CatalogBundle first = empty.merge(patch);
        Assert.assertEquals("BUS.B", first.mapper().mappedTable("S.A"));
        Assert.assertEquals(1, first.dictionary().entries().size());
        Assert.assertEquals(first.fingerprint(), first.merge(patch).fingerprint());
        Assert.assertEquals(
                first.fingerprint(), CatalogBundle.restore(first.content()).fingerprint());
        Map<String, Object> updated = new java.util.LinkedHashMap<>(field);
        updated.put("field_name_cn", "账户编号");
        updated.remove("source_file");
        updated.remove("source_locations");
        CatalogBundle second =
                first.merge(
                        Map.of(
                                "format_version",
                                1,
                                "names",
                                List.of(updated),
                                "sources",
                                List.of(Map.of("file", "b"), Map.of("file", "a"))));
        Assert.assertEquals(
                "original.xlsx", second.dictionary().entries().get(0).get("source_file"));
        Assert.assertEquals(first.mapper().mappings(), second.mapper().mappings());
        Assert.assertEquals(1, ((Map<?, ?>) first.differences(second).get("names")).get("updated"));
        Assert.assertEquals(
                second.fingerprint(), second.merge(Map.of("format_version", 1)).fingerprint());
        CatalogBundle deleted =
                second.merge(
                        Map.of(
                                "format_version",
                                1,
                                "names",
                                List.of(
                                        Map.of(
                                                "operation",
                                                "delete",
                                                "source_type",
                                                "east",
                                                "table_name_en",
                                                "ACCOUNT",
                                                "field_name_en",
                                                "ID")),
                                "mappings",
                                List.of(Map.of("operation", "delete", "source", "S.A"))));
        Assert.assertEquals(
                1, ((Map<?, ?>) second.differences(deleted).get("names")).get("deleted"));
        Assert.assertEquals(1, ((Map<?, ?>) empty.differences(first).get("mappings")).get("added"));
        Assert.assertEquals(
                deleted.fingerprint(), deleted.merge(Map.of("format_version", 1)).fingerprint());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> first.merge(Map.of("format_version", 1, "names", List.of(field, field))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        first.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "mappings",
                                        List.of(Map.of("source", "BUS.B", "target", "S.A")))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        first.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "mappings",
                                        List.of(Map.of("source", "S.A", "target", "invalid")))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        first.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "mappings",
                                        List.of(
                                                Map.of(
                                                        "source", "S.A", "target", "S.C", "sheets",
                                                        "bad")))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        first.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "mappings",
                                        List.of(Map.of("source", "S.A", "operation", "replace")))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> first.merge(Map.of("format_version", 1, "names", "bad")));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> first.merge(Map.of("format_version", 1, "typo", List.of())));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> first.merge(Map.of("format_version", 2)));
        Assert.assertThrows(IllegalArgumentException.class, () -> first.merge(null));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> first.merge(Map.of("format_version", 1, "note", 123)));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> first.merge(Map.of("format_version", 1, "note", "x".repeat(1001))));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        first.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "names",
                                        List.of(Map.of("source_type", "east")))));
    }

    @Test
    public void testScopedLakeRulesRoundTripAlongsideLegacyRules() {
        var base = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
        var next =
                base.merge(
                        Map.of(
                                "format_version",
                                1,
                                "mappings",
                                List.of(
                                        Map.of(
                                                "source",
                                                "S.A",
                                                "target",
                                                "S.B",
                                                "sheets",
                                                List.of("old")),
                                        Map.of(
                                                "source",
                                                "S.A",
                                                "target",
                                                "S.B",
                                                "source_application",
                                                "App",
                                                "target_application",
                                                "Other",
                                                "sheets",
                                                List.of("bound")))));
        Assert.assertEquals("S.B", next.mapper().mappedTable("S.A"));
        Assert.assertEquals(
                ScopedReference.encode("Other", "S.B"),
                next.mapper().mappedTable(ScopedReference.encode("App", "S.A")));
        Assert.assertEquals(
                next.fingerprint(), CatalogBundle.restore(next.content()).fingerprint());
        Assert.assertEquals(
                next.fingerprint(), next.merge(Map.of("format_version", 1)).fingerprint());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        base.merge(
                                Map.of(
                                        "format_version",
                                        1,
                                        "mappings",
                                        List.of(
                                                Map.of(
                                                        "source",
                                                        "S.A",
                                                        "target",
                                                        "S.B",
                                                        "source_application",
                                                        "App")))));
        var deleted =
                next.merge(
                        Map.of(
                                "format_version",
                                1,
                                "mappings",
                                List.of(
                                        Map.of(
                                                "source",
                                                "S.A",
                                                "source_application",
                                                "App",
                                                "operation",
                                                "delete"))));
        Assert.assertEquals(1, deleted.mapper().mappings().size());
        Assert.assertEquals("S.B", deleted.mapper().mappedTable("S.A"));
        var metadata =
                new DqcMetadataCatalog(
                        true,
                        List.of(new DqcTable("1", "App", "S", "T", "名字", "", "Y")),
                        List.of());
        var dqc = next.withMetadata(metadata);
        Assert.assertEquals(dqc.fingerprint(), CatalogBundle.restore(dqc.content()).fingerprint());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> dqc.merge(Map.of("format_version", 1, "sources", List.of())));
        Assert.assertTrue(dqc.merge(Map.of("format_version", 1)).metadata().enabled());
        Assert.assertEquals(
                1,
                ((Map<?, ?>) DqcMetadataCatalog.disabled().differences(metadata).get("tables"))
                        .get("added"));
        Assert.assertEquals(
                1,
                ((Map<?, ?>) metadata.differences(DqcMetadataCatalog.disabled()).get("tables"))
                        .get("deleted"));
        Assert.assertEquals(
                0, ((Map<?, ?>) metadata.differences(metadata).get("tables")).get("updated"));
    }
}
