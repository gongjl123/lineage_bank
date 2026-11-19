package com.icbc.val.domain.model.lineage.catalog;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import org.junit.Test;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class NameDictionaryTest {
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
    public void testResolvesChineseNamesWithoutChangingIdentifiers() {
        NameDictionary dictionary =
                new NameDictionary(
                        List.of(
                                entry("east", "JGXXB", "NBJGH", "机构信息表", "内部机构号"),
                                entry("ybt", "YBT_T_10_20", "NBJGH", "一表通机构表", "内部机构号")),
                        List.of(Map.of("file", "seed.json")),
                        "database",
                        "2026-10-21T00:00:00Z");

        Assert.assertEquals(
                List.of("east", "JGXXB"), NameDictionary.dictionaryKey("EAST.BD_ODS_JGXXB"));
        Assert.assertEquals(
                List.of("east", "JGXXB"), NameDictionary.dictionaryKey("EAST.T_EAST_YBT_JGXXB"));
        Assert.assertEquals(
                List.of("ybt", "YBT_T_10_20"), NameDictionary.dictionaryKey("YBT.YBT_T_10_20_V21"));
        Assert.assertTrue(NameDictionary.dictionaryKey("NO_DOT").isEmpty());
        Assert.assertTrue(NameDictionary.dictionaryKey("OTHER.TABLE").isEmpty());

        Map<String, Object> east =
                node(
                        "column:EAST.BD_ODS_JGXXB::NBJGH",
                        "column",
                        "EAST.BD_ODS_JGXXB::NBJGH",
                        "NBJGH");
        Map<String, Object> metadata = dictionary.metadata(east);
        Assert.assertEquals("内部机构号", metadata.get("chinese_name"));
        Assert.assertEquals("机构信息表", metadata.get("table_chinese_name"));
        Assert.assertEquals("matched", metadata.get("name_status"));
        Assert.assertEquals("内部机构号", dictionary.decorate(east).get("chinese_name"));

        Map<String, Object> conflict = new LinkedHashMap<>(east);
        conflict.put("original_names", List.of("YBT.YBT_T_10_20::NBJGH"));
        Assert.assertEquals("", dictionary.metadata(conflict).get("table_chinese_name"));
        Assert.assertEquals("matched", dictionary.metadata(conflict).get("name_status"));
        Map<String, Object> unmatched =
                node(
                        "column:EAST.BD_ODS_JGXXB::MISSING",
                        "column",
                        "EAST.BD_ODS_JGXXB::MISSING",
                        "MISSING");
        Assert.assertEquals("unmatched", dictionary.metadata(unmatched).get("name_status"));
        Assert.assertEquals(
                "not_applicable",
                dictionary
                        .metadata(node("column:S.T::X", "column", "S.T::X", "X"))
                        .get("name_status"));
        Assert.assertEquals(
                "not_applicable",
                dictionary
                        .metadata(node("constant:x", "constant", "CONST:x", "x"))
                        .get("name_status"));
        Assert.assertEquals(2, dictionary.entries().size());
        Assert.assertEquals(2, dictionary.summary().get("fields"));
        Assert.assertTrue(NameDictionary.empty().entries().isEmpty());
    }

    @Test
    public void testRejectsInvalidOrAmbiguousDictionaryRows() {
        Map<String, Object> valid = entry("east", "JGXXB", "NBJGH", "机构表", "机构号");
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new NameDictionary(List.of(valid, valid), List.of(), "seed", null));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NameDictionary(
                                List.of(
                                        entry("east", "JGXXB", "NBJGH", "机构表", "机构号"),
                                        entry("east", "JGXXB", "NAME", "另一名称", "名称")),
                                List.of(),
                                "seed",
                                null));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NameDictionary(
                                List.of(entry("ybt", "INVALID", "FIELD", "表", "字段")),
                                List.of(),
                                "seed",
                                null));
    }
}
