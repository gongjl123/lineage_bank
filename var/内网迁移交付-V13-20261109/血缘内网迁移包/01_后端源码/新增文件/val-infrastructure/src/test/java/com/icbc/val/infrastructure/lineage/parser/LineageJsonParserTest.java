package com.icbc.val.infrastructure.lineage.parser;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.LineageIssue;

import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;

import org.junit.Assert;

import org.junit.Test;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LineageJsonParserTest {
    private final LineageJsonParser parser = new LineageJsonParser();

    @Test
    public void testInvalidJsonAndSchemaReturnStructuredErrors() {
        Assert.assertNotNull(parser.objectMapper());
        for (String json : List.of("{\"x\":1,\"x\":2}", "{\"x\":NaN}", "{")) {
            try {
                parser.parse(json, "bad.json");
                Assert.fail("Expected invalid JSON");
            } catch (LineageDataValidationException exception) {
                Assert.assertEquals("INVALID_JSON", exception.getIssues().get(0).code());
                Assert.assertEquals(
                        LineageIssue.Severity.ERROR, exception.getIssues().get(0).severity());
            }
        }
    }
}
