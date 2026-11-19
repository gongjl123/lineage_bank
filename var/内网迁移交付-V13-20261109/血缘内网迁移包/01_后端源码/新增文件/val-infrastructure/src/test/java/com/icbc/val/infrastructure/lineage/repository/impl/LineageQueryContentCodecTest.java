package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.query.LineageQueryRecordDO;
import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO.Kind;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageQueryContentCodecTest {
    private final ObjectMapper json = new ObjectMapper();
    private final LineageQueryContentCodec codec = new LineageQueryContentCodec(json);

    @Test
    public void testObjectKeyOrderDoesNotChangePayloadOrSharedContentIdentity() throws Exception {
        for (int size : List.of(1, 2000)) {
            var first = new LinkedHashMap<String, Object>();
            first.put("z", "SQL 'quoted' " + "x".repeat(size));
            first.put("a", List.of("second", "first"));
            var second = new LinkedHashMap<String, Object>();
            second.put("a", first.get("a"));
            second.put("z", first.get("z"));
            var left = new LinkedHashMap<String, Object>();
            left.put("target", "S.T::C");
            left.put("logic", first);
            var right = new LinkedHashMap<String, Object>();
            right.put("logic", second);
            right.put("target", "S.T::C");
            Assert.assertEquals(
                    codec.split(row(Kind.EVIDENCE, left)), codec.split(row(Kind.EVIDENCE, right)));
        }
        Assert.assertFalse(
                json.isEnabled(
                        com.fasterxml.jackson.databind.SerializationFeature
                                .ORDER_MAP_ENTRIES_BY_KEYS));
    }

    @Test
    public void testSplitSharedLargeFieldsPreserveCompleteResponse() throws Exception {
        for (var spec :
                Map.of(
                                Kind.EVIDENCE,
                                "logic",
                                Kind.DEFINITION,
                                "transform_logic",
                                Kind.BUSINESS_BRANCH,
                                "label_values",
                                Kind.BUSINESS_DIAGNOSTIC,
                                "labels")
                        .entrySet()) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("target", "S.T::C");
            detail.put(spec.getValue(), List.of(Map.of("条件", "中文条件".repeat(400))));
            var content = codec.split(row(spec.getKey(), detail));
            Assert.assertNotNull(content.id());
            Assert.assertEquals(64, content.id().length());
            Assert.assertFalse(json.readTree(content.detail()).has(spec.getValue()));
            var restored =
                    (com.fasterxml.jackson.databind.node.ObjectNode)
                            json.readTree(content.sharedDetail());
            restored.setAll(
                    (com.fasterxml.jackson.databind.node.ObjectNode)
                            json.readTree(content.detail()));
            Assert.assertEquals(json.valueToTree(detail), restored);
            detail.put("target", "OTHER.TABLE::C");
            Assert.assertEquals(content.id(), codec.split(row(spec.getKey(), detail)).id());
        }
    }

    @Test
    public void testSplitSmallAndUnselectedDetailsRemainInline() throws Exception {
        for (var row :
                List.of(
                        row(Kind.EVIDENCE, Map.of("logic", Map.of("expression", "A.ID"))),
                        row(Kind.EVIDENCE, Map.of("target", "S.T")),
                        row(Kind.STATS, Map.of("large", "x".repeat(5000))))) {
            var content = codec.split(row);
            Assert.assertNull(content.id());
            Assert.assertNull(content.sharedDetail());
            Assert.assertEquals(json.valueToTree(row.detail()), json.readTree(content.detail()));
        }
    }

    private LineageQueryRecordDO row(Kind kind, Map<String, Object> detail) {
        return new LineageQueryRecordDO(
                "r", "raw", kind, 0, null, "S.T::C", null, "S.T", "", "", "", detail);
    }
}
