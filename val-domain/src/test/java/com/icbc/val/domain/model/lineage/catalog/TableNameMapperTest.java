package com.icbc.val.domain.model.lineage.catalog;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class TableNameMapperTest {
    private Map<String, Object> node(String id, String type, String qualified, String name) {
        return new LinkedHashMap<>(
                Map.of(
                        "id",
                        id,
                        "type",
                        type,
                        "qualified_name",
                        qualified,
                        "name",
                        name,
                        "namespace",
                        qualified.contains(".")
                                ? qualified.substring(0, qualified.indexOf('.'))
                                : ""));
    }

    private Map<String, Object> entry(
            String sourceType, String table, String field, String tableCn, String fieldCn) {
        return new LinkedHashMap<>(
                Map.of(
                        "source_type",
                        sourceType,
                        "table_name_en",
                        table,
                        "field_name_en",
                        field,
                        "table_name_cn",
                        tableCn,
                        "field_name_cn",
                        fieldCn,
                        "source_file",
                        "seed.json",
                        "source_locations",
                        List.of("row:1")));
    }

    @Test
    public void testMapsTableNamesAndBuildsCatalogMetadata() {
        TableNameMapper mapper =
                new TableNameMapper(
                        Map.of("src.a", "bus.b", "SRC.C", "BUS.B", "SRC.SAME", "SRC.SAME"),
                        Map.of("SRC.A", List.of("sheet-b", "sheet-a", "sheet-a")),
                        "mapping.xlsx",
                        "file-sha",
                        "database",
                        "2026-10-21T00:00:00Z");

        Assert.assertEquals("BUS.B", mapper.mappedTable("src.a"));
        Map<String, Object> table = mapper.decorate(node("table:SRC.A", "table", "SRC.A", "A"));
        Assert.assertEquals("BUS.B", table.get("display_qualified_name"));
        Assert.assertEquals(2, table.get("mapped_source_count"));
        Assert.assertEquals(List.of("sheet-a", "sheet-b"), table.get("mapping_sheets"));
        Map<String, Object> column =
                mapper.decorate(node("column:SRC.A::ID", "column", "SRC.A::ID", "ID"));
        Assert.assertEquals("BUS.B::ID", column.get("display_qualified_name"));

        Map<String, Object> constant =
                mapper.decorate(node("constant:x", "constant", "CONST:x", "x"));
        Assert.assertEquals("", constant.get("display_table"));
        Map<String, Object> summary = mapper.summary();
        Assert.assertEquals(3, summary.get("unique_sources"));
        Assert.assertEquals(2L, summary.get("changed_sources"));
        Assert.assertEquals(1L, summary.get("duplicate_targets"));
        Assert.assertEquals(List.of("sheet-a", "sheet-b"), mapper.sheets("src.a"));
        Assert.assertEquals(3, mapper.mappings().size());
        Map<String, Object> catalog = mapper.catalog("bus.b", 1, 1);
        Assert.assertEquals(2, catalog.get("total"));
        Assert.assertEquals(1, ((List<?>) catalog.get("items")).size());
        Assert.assertFalse(String.valueOf(summary.get("configuration_fingerprint")).isBlank());
        Assert.assertTrue(TableNameMapper.empty().mappings().isEmpty());
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new TableNameMapper(
                                Map.of("SRC.A", "BUS.B", "BUS.B", "BUS.C"),
                                Map.of(),
                                "",
                                "",
                                "memory",
                                null));
    }
}
