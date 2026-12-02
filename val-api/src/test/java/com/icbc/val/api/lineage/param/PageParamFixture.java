package com.icbc.val.api.lineage.param;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;

final class PageParamFixture {
    private PageParamFixture() {
        throw new IllegalStateException("Utility class");
    }

    static void assertBinding(Class<? extends LineagePageParam> type, String sample)
            throws Exception {
        var json = new ObjectMapper();
        var input = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(sample);
        var param = json.treeToValue(input, type);
        Assert.assertEquals(14, param.offset());
        var output = json.valueToTree(param);
        Assert.assertEquals(3, output.path("begNum").asInt());
        Assert.assertEquals(7, output.path("fetchNum").asInt());
        for (var fields = input.fields(); fields.hasNext(); ) {
            var field = fields.next();
            if (field.getValue().isTextual()) {
                Assert.assertEquals(field.getKey(), "value", output.path(field.getKey()).asText());
                input.putNull(field.getKey());
            }
        }
        output = json.valueToTree(json.treeToValue(input, type));
        for (var fields = input.fields(); fields.hasNext(); ) {
            var field = fields.next();
            if (field.getValue().isNull()) {
                Assert.assertEquals("", output.path(field.getKey()).asText());
            }
        }
    }
}
