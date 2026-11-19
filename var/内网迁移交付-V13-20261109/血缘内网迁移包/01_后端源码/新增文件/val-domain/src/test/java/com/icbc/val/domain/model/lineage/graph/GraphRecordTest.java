package com.icbc.val.domain.model.lineage.graph;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@RunWith(MockitoJUnitRunner.class)
public class GraphRecordTest {
    private final ObjectMapper json = new ObjectMapper();

    private Map<String, Object> source(boolean definition, boolean mapped, boolean corrected) {
        Map<String, Object> source = new LinkedHashMap<>();
        List<String> keys =
                definition
                        ? List.of(
                                "id",
                                "document",
                                "index",
                                "target",
                                "script_name",
                                "sources",
                                "transform_logic",
                                "metadata",
                                "business_line")
                        : List.of(
                                "id",
                                "source",
                                "target",
                                "document",
                                "derivation_id",
                                "derivation_index",
                                "source_index",
                                "path",
                                "logic_path",
                                "logic_inherited",
                                "logic",
                                "metadata",
                                "script_name",
                                "business_line");
        keys.forEach(key -> source.put(key, key));
        if (mapped) {
            source.put(definition ? "original_target" : "original_source", "source");
            source.put(definition ? "original_sources" : "original_target", "target");
            source.put("mapping_applied", true);
        }
        if (!definition) {
            source.put("logic_path", null);
            source.put("sql_analysis", Map.of("status", "fallback"));
            if (corrected) {
                source.put("value_lineage_correction", Map.of("type", "path"));
            }
        }
        return source;
    }

    @Test
    public void testAllLayoutsPreserveFieldsNullValuesIterationOrderAndJson() throws Exception {
        for (boolean mapped : List.of(false, true)) {
            for (boolean definition : List.of(false, true)) {
                for (boolean corrected : definition ? List.of(false) : List.of(false, true)) {
                    Map<String, Object> expected = source(definition, mapped, corrected);
                    Map<String, Object> row =
                            definition
                                    ? GraphRecord.definition(expected, mapped)
                                    : GraphRecord.relation(expected, mapped);
                    Assert.assertEquals(expected, row);
                    Assert.assertEquals(row, expected);
                    Assert.assertEquals(expected.hashCode(), row.hashCode());
                    Assert.assertEquals(expected.size(), row.entrySet().size());
                    Assert.assertEquals(
                            new ArrayList<>(expected.keySet()), new ArrayList<>(row.keySet()));
                    Assert.assertEquals(
                            json.writeValueAsString(expected), json.writeValueAsString(row));
                    Map<String, Object> copied = new LinkedHashMap<>();
                    row.forEach(copied::put);
                    Assert.assertEquals(expected, copied);
                    Assert.assertThrows(NullPointerException.class, () -> row.forEach(null));
                    Assert.assertNull(row.get("absent"));
                    Assert.assertNull(row.get(null));
                    Assert.assertFalse(row.containsKey(null));
                    Assert.assertFalse(row.containsKey("absent"));
                    Assert.assertFalse(row.entrySet().contains("not an entry"));
                    Assert.assertFalse(
                            row.entrySet()
                                    .contains(
                                            new java.util.AbstractMap.SimpleImmutableEntry<>(
                                                    "absent", null)));
                    if (!definition) {
                        Assert.assertTrue(row.containsKey("logic_path"));
                        Assert.assertNull(row.getOrDefault("logic_path", "fallback"));
                        Assert.assertEquals("fallback", row.getOrDefault("absent", "fallback"));
                        Assert.assertTrue(
                                row.entrySet()
                                        .contains(
                                                new java.util.AbstractMap.SimpleImmutableEntry<>(
                                                        "logic_path", null)));
                    }
                    var iterator = row.entrySet().iterator();
                    while (iterator.hasNext()) {
                        iterator.next();
                    }
                    Assert.assertThrows(NoSuchElementException.class, iterator::next);
                    expected.put("target", "caller mutation");
                    Assert.assertEquals("target", row.get("target"));
                }
            }
        }
    }

    @Test
    public void testRowsRejectMutationAndUnexpectedFields() {
        Map<String, Object> input = source(false, false, false);
        Map<String, Object> row = GraphRecord.relation(input, false);
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> row.put("target", "changed"));
        Assert.assertThrows(UnsupportedOperationException.class, () -> row.remove("target"));
        Assert.assertThrows(UnsupportedOperationException.class, () -> row.putAll(Map.of()));
        Assert.assertThrows(UnsupportedOperationException.class, row::clear);
        var iterator = row.entrySet().iterator();
        var entry = iterator.next();
        Assert.assertThrows(UnsupportedOperationException.class, () -> entry.setValue("changed"));
        Assert.assertThrows(UnsupportedOperationException.class, iterator::remove);
        input.remove("target");
        Assert.assertThrows(
                IllegalArgumentException.class, () -> GraphRecord.relation(input, false));
        input.put("unexpected", "would lose a field");
        Assert.assertThrows(
                IllegalArgumentException.class, () -> GraphRecord.relation(input, false));
    }
}
