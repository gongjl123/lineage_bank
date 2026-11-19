package com.icbc.val.app.api.impl.lineage.converter;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter;
import java.util.Map;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageResponseConverterTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Test
    public void testQueryProjectionsUseHostNamesAndPagesWhileImportPayloadsStayStable()
            throws Exception {
        try (var input = getClass().getResourceAsStream("/typed-response-contracts.json")) {
            JsonNode examples = JSON.readTree(input);
            JsonNode expectedExamples;
            try (var expectedInput =
                    getClass().getResourceAsStream("/intranet-response-contracts.json")) {
                expectedExamples = JSON.readTree(expectedInput);
            }
            int exampleIndex = 0;
            for (JsonNode example : examples) {
                String model = example.path("model").asText();
                JsonNode expected = expectedExamples.get(exampleIndex++).get("body");
                // Import jobs already return a typed DTO; its wire contract is in
                // LineageImportJobDTOTest.
                if ("ImportJob".equals(model)
                        || "CatalogRelease".equals(model)
                        || "CatalogReleaseSummary".equals(model)) {
                    continue;
                }
                String methodName = Character.toLowerCase(model.charAt(0)) + model.substring(1);
                java.util.Set<String> paged =
                        java.util.Set.of(
                                "tableMappings",
                                "mappingStatus",
                                "businessTags",
                                "businessBranches",
                                "businessEvidence",
                                "evidencePage",
                                "definitionsPage",
                                "documents",
                                "nodes",
                                "issuesPage");
                boolean page = paged.contains(methodName);
                var method =
                        page
                                ? LineageResponseConverter.class.getMethod(
                                        methodName, Object.class, int.class)
                                : LineageResponseConverter.class.getMethod(
                                        methodName, Object.class);
                Map<String, Object> row =
                        JSON.convertValue(example.get("body"), new TypeReference<>() {});
                Object dto = page ? method.invoke(null, row, 50) : method.invoke(null, row);
                Assert.assertEquals(model, expected, JSON.readTree(JSON.writeValueAsBytes(dto)));
            }
        }
    }

    @Test
    public void testDynamicExtensionContentIsPreserved() throws Exception {
        JsonNode source =
                JSON.readTree(
                        "{\"version\":7,\"content\":{\"extension\":{\"version\":1,\"tags\":[\"a\",\"b\"]}}}");
        var dto = LineageResponseConverter.catalog(JSON.convertValue(source, Map.class));
        Assert.assertEquals(source, JSON.readTree(JSON.writeValueAsBytes(dto)));
        Assert.assertSame(dto, LineageResponseConverter.catalog(dto));
        Assert.assertNull(LineageResponseConverter.catalog(null));
    }
}
