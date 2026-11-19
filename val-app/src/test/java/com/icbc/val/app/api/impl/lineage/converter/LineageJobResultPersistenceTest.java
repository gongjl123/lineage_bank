package com.icbc.val.app.api.impl.lineage.converter;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageJobResultPersistenceTest {
    @Test
    public void testTaskStorageKeepsHistoricalKeysWhileHttpUsesCamelCase() throws Exception {
        var json = new ObjectMapper();
        int checked = 0;
        try (var input = getClass().getResourceAsStream("/typed-response-contracts.json")) {
            for (var example : json.readTree(input)) {
                if (!"WriteResult".equals(example.path("model").asText())) {
                    continue;
                }
                var expected = example.path("body");
                var dto =
                        LineageResponseConverter.writeResult(
                                json.convertValue(expected, Map.class));
                var stored = LineageJobResultPersistence.toMap(dto);
                Assert.assertEquals(expected, json.readTree(json.writeValueAsBytes(stored)));
                var restored = LineageResponseConverter.writeResult(stored);
                Assert.assertEquals(json.valueToTree(dto), json.valueToTree(restored));
                Assert.assertFalse(json.valueToTree(dto).has("dry_run"));
                checked++;
            }
        }
        Assert.assertTrue("Historical persisted import result examples must run", checked > 0);
    }
}
