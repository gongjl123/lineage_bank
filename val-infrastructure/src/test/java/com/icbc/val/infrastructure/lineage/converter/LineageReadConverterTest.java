package com.icbc.val.infrastructure.lineage.converter;

import org.junit.Assert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.query.LineageProjectionRecordDO;
import com.icbc.val.infrastructure.entity.LineageEdgeLinesEntity;
import com.icbc.val.infrastructure.entity.LineageNeighborEntity;
import com.icbc.val.infrastructure.entity.LineageNodeMetricsEntity;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import com.icbc.val.infrastructure.entity.LineageQueryDetailEntity;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class LineageReadConverterTest {
    private final LineageReadConverter converter = new LineageReadConverter(new ObjectMapper());

    @Test
    public void testProjectionPreservesFieldsAndWrapsInvalidJson() {
        var result =
                converter.projection(
                        new LineageProjectionEntity(
                                "p", "{\"target\":\"S.T\",\"count\":2,\"optional\":null}", 100));
        Assert.assertEquals("p", result.id());
        Assert.assertEquals("S.T", result.detail().get("target"));
        Assert.assertEquals(2, result.detail().get("count"));
        Assert.assertTrue(result.detail().containsKey("optional"));
        Assert.assertNull(result.detail().get("optional"));
        Assert.assertTrue(
                converter
                        .projection(new LineageProjectionEntity("empty", "{}", 2))
                        .detail()
                        .isEmpty());
        for (String invalid : List.of("bad", "[]")) {
            var failure =
                    Assert.assertThrows(
                            LineageStorageException.class,
                            () ->
                                    converter.projection(
                                            new LineageProjectionEntity("bad-row", invalid, 0)));
            Assert.assertEquals(
                    "Cannot read persisted lineage projection: bad-row", failure.getMessage());
            Assert.assertNotNull(failure.getCause());
        }
    }

    @Test
    public void testNeighborPreservesDirectionAndLongEvidenceCount() {
        var result =
                converter.neighbor(new LineageNeighborEntity("source", "target", 3_000_000_000L));
        Assert.assertEquals("source", result.source());
        Assert.assertEquals("target", result.target());
        Assert.assertEquals(3_000_000_000L, result.evidenceCount());
        Assert.assertEquals(
                0L,
                converter.neighbor(new LineageNeighborEntity("self", "self", 0)).evidenceCount());
    }

    @Test
    public void testQueryRecordMergesSharedContentAndRejectsIncompletePublication() {
        var restored =
                converter.queryRecord(
                        new LineageQueryDetailEntity(
                                "r",
                                "{\"target\":\"S.T\"}",
                                "shared",
                                "{\"logic\":{\"expression\":\"A.ID\"}}"));
        Assert.assertEquals("r", restored.id());
        Assert.assertEquals("S.T", restored.detail().get("target"));
        Assert.assertTrue(restored.detail().containsKey("logic"));
        Assert.assertEquals(
                1,
                converter
                        .queryRecord(
                                new LineageQueryDetailEntity("plain", "{\"count\":1}", null, null))
                        .detail()
                        .get("count"));
        Assert.assertThrows(
                LineageStorageException.class,
                () ->
                        converter.queryRecord(
                                new LineageQueryDetailEntity("r", "{}", "missing", null)));
        Assert.assertThrows(
                LineageStorageException.class,
                () -> converter.queryRecord(new LineageQueryDetailEntity("r", "bad", null, null)));
        Assert.assertThrows(
                LineageStorageException.class,
                () ->
                        converter.queryRecord(
                                new LineageQueryDetailEntity("r", "{}", "shared", "bad")));
        var override =
                converter.queryRecord(
                        new LineageQueryDetailEntity(
                                "r",
                                "{\"target\":\"new\",\"optional\":null}",
                                "shared",
                                "{\"target\":\"old\",\"count\":3}"));
        Assert.assertEquals("new", override.detail().get("target"));
        Assert.assertEquals(3, override.detail().get("count"));
        Assert.assertTrue(override.detail().containsKey("optional"));
        Assert.assertNull(override.detail().get("optional"));
    }

    @Test
    public void testEdgeLinesFiltersNullAndBlankThenDeduplicatesAndSorts() {
        var result =
                converter.edgeLines(
                        new LineageEdgeLinesEntity(
                                "source", "target", "[\"YBT\",null,\"\",\"  \",\"EAST\",\"YBT\"]"));
        Assert.assertEquals(List.of("EAST", "YBT"), result);
        Assert.assertTrue(
                converter
                        .edgeLines(new LineageEdgeLinesEntity("source", "target", "[]"))
                        .isEmpty());
    }

    @Test
    public void testEdgeLinesWrapsInvalidJson() {
        for (String invalid : List.of("bad", "{}")) {
            var failure =
                    Assert.assertThrows(
                            LineageStorageException.class,
                            () ->
                                    converter.edgeLines(
                                            new LineageEdgeLinesEntity(
                                                    "source", "target", invalid)));
            Assert.assertEquals("Cannot read business line projection", failure.getMessage());
            Assert.assertNotNull(failure.getCause());
        }
    }

    @Test
    public void testNodeAddsMetricsWithoutChangingOriginalProjection() {
        var row =
                new LineageProjectionRecordDO("node", Map.of("name", "字段", "upstream_count", 99L));
        var result = converter.node(row, new LineageNodeMetricsEntity("node", 1, 2, 3, 4, true));
        Assert.assertEquals("node", result.id());
        Assert.assertEquals(
                Map.of(
                        "name",
                        "字段",
                        "upstream_count",
                        1L,
                        "downstream_count",
                        2L,
                        "field_count",
                        3L,
                        "self_reference_count",
                        4L,
                        "multi_node_cycle",
                        true),
                result.detail());
        Assert.assertEquals(Map.of("name", "字段", "upstream_count", 99L), row.detail());
        var empty = converter.node(row, new LineageNodeMetricsEntity("node", 0, 0, 0, 0, false));
        Assert.assertEquals(0L, empty.detail().get("upstream_count"));
        Assert.assertFalse((Boolean) empty.detail().get("multi_node_cycle"));
    }
}
