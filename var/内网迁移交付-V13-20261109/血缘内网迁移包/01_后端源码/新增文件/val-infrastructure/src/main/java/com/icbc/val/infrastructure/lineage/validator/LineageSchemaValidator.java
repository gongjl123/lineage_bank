package com.icbc.val.infrastructure.lineage.validator;

import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.Comparator;
import java.util.List;

/** 加载本地 JSON Schema 校验输入结构；校验问题排序后最多返回 50 条，避免异常响应过大。 */
@Component
public class LineageSchemaValidator {

    private final Schema lineageSchema;
    private final Schema legacySchema;

    public LineageSchemaValidator() {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                        .pathType(PathType.LEGACY).build()));
        lineageSchema = load(registry, "/schemas/lineage.schema.json");
        legacySchema = load(registry, "/schemas/legacy.schema.json");
    }

    public void validate(JsonNode data, boolean standard, String filename) {
        List<LineageIssue> issues = (standard ? lineageSchema : legacySchema).validate(data).stream()
                .sorted(Comparator.comparing((Error error) -> error.getInstanceLocation().toString())
                        .thenComparing(Error::getMessage))
                .limit(50)
                .map(error -> LineageIssue.of("SCHEMA_ERROR",
                        abbreviate(error.getInstanceLocation() + ": " + error.getMessage()), filename,
                        error.getInstanceLocation().toString(), LineageIssue.Severity.ERROR))
                .toList();
        if (!issues.isEmpty()) {
            throw new LineageDataValidationException(issues);
        }
    }

    private Schema load(SchemaRegistry registry, String path) {
        try (InputStream stream = LineageSchemaValidator.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("Missing schema resource: " + path);
            }
            return registry.getSchema(stream);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("Unable to load schema: " + path, exception);
        }
    }

    private String abbreviate(String message) {
        return message.length() <= 600 ? message : message.substring(0, 600);
    }
}
