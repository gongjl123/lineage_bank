package com.icbc.val.infrastructure.lineage.parser;

import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

/** 严格解析上传 JSON；兼容文件开头的 UTF-8 BOM，并把解析失败转换为可定位到文件的校验问题。 */
@Component
public class LineageJsonParser {

    private final ObjectMapper objectMapper;

    public LineageJsonParser() {
        JsonFactory factory = JsonFactory.builder()
                .enable(JsonFactory.Feature.INTERN_FIELD_NAMES)
                .build();
        // 重复键不能按“后者覆盖前者”静默接受，否则校验和实际导入可能理解为不同数据。
        factory.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.objectMapper = new ObjectMapper(factory);
    }

    public JsonNode parse(String text, String filename) {
        try {
            String value = text != null && text.startsWith("\ufeff") ? text.substring(1) : text;
            return objectMapper.readTree(value);
        } catch (IOException | RuntimeException exception) {
            LineageIssue issue = LineageIssue.of("INVALID_JSON", safeMessage(exception), filename,
                    "", LineageIssue.Severity.ERROR);
            throw new LineageDataValidationException(List.of(issue));
        }
    }

    public ObjectMapper objectMapper() {
        return objectMapper;
    }

    private String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }
}
