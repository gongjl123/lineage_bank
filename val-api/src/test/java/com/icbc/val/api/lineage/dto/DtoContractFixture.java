package com.icbc.val.api.lineage.dto;

import org.junit.Assert;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;

/** 独立历史响应样本；每个测试类显式指定自己的 DTO 与样本。 */
final class DtoContractFixture {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private DtoContractFixture() {
        throw new IllegalStateException("Utility class");
    }

    static void assertExamples(Class<?> expectedType, int... indices) throws Exception {
        try (var input =
                DtoContractFixture.class.getResourceAsStream("/intranet-response-contracts.json")) {
            JsonNode examples = JSON.readTree(input);
            for (int index : indices) {
                JsonNode example = examples.get(index);
                String canonical =
                        example.path("javaType")
                                .asText()
                                .replaceAll(
                                        "Lineage([A-Za-z]+DTO)",
                                        "com.icbc.val.api.lineage.dto.Lineage$1");
                JavaType type = JSON.getTypeFactory().constructFromCanonical(canonical);
                Object dto = construct(example.get("body"), type);
                JavaType owner =
                        type.getRawClass() == com.icbc.val.common.PlainPage.class
                                ? type.containedType(0)
                                : type;
                Assert.assertEquals(expectedType, owner.getRawClass());
                Assert.assertFalse(dto instanceof java.util.Map);
                Assert.assertEquals(
                        "sample " + index + ": " + example.path("model").asText(),
                        example.get("body"),
                        JSON.readTree(JSON.writeValueAsBytes(dto)));
            }
        }
    }

    // Build records using their public constructor, preserving explicit null vs absent.

    // Expected JSON is captured independently from the previous implementation.

    private static Object construct(JsonNode node, JavaType type) throws Exception {

        if (node == null || node.isNull()) {
            return null;
        }

        if (type.isCollectionLikeType()) {

            List<Object> values = new ArrayList<>();

            for (JsonNode item : node) {
                values.add(construct(item, type.getContentType()));
            }

            return List.copyOf(values);
        }

        Class<?> raw = type.getRawClass();

        if (raw == com.icbc.val.common.PlainPage.class) {

            return constructPage(node, type);
        }

        if (!raw.isRecord()) {
            return JSON.convertValue(node, type);
        }

        return constructRecord(node, type, raw);
    }

    private static Object constructRecord(JsonNode node, JavaType type, Class<?> raw) throws Exception {
        RecordComponent[] components = raw.getRecordComponents();

        Class<?>[] signature = new Class<?>[components.length];

        Object[] values = new Object[components.length];

        for (int index = 0; index < components.length; index++) {

            RecordComponent field = components[index];

            signature[index] = field.getType();

            JsonProperty property = field.getAccessor().getAnnotation(JsonProperty.class);

            String key = property == null ? field.getName() : property.value();

            JavaType member =
                    JSON.getTypeFactory().constructType(field.getGenericType(), type.getBindings());

            if (field.getType() == LineageNullableFieldDTO.class) {

                values[index] =
                        node.has(key)
                                ? new LineageNullableFieldDTO<>(
                                        construct(node.get(key), member.containedType(0)))
                                : null;

            } else {
                values[index] = construct(node.get(key), member);
            }
        }

        return raw.getDeclaredConstructor(signature).newInstance(values);
    }

    private static Object constructPage(JsonNode node, JavaType type) throws Exception {
        var page = new com.icbc.val.common.PlainPage<Object>();

        List<Object> items = new ArrayList<>();

        for (JsonNode item : node.path("list")) {
            items.add(construct(item, type.containedType(0)));
        }

        page.setList(items);
        page.setTotalNum(node.path("totalNum").asLong());

        page.setPageNum(node.path("pageNum").asInt());
        page.setPageSize(node.path("pageSize").asInt());

        page.setSize(node.path("size").asInt());
        page.setPages(node.path("pages").asInt());

        return page;
    }
}
