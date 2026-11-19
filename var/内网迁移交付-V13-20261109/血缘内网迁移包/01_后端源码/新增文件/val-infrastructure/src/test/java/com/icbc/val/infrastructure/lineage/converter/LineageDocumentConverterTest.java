package com.icbc.val.infrastructure.lineage.converter;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.enums.BusinessLine;

import com.icbc.val.domain.model.lineage.NormalizedDocument;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageDocumentConverterTest {

    private LineageJsonParser parser;
    private LineageSchemaValidator schema;
    private LineageSemanticValidator semantics;
    private LineageDocumentConverter adapter;

    @Before
    public void setUp() {
        parser = new LineageJsonParser();
        schema = new LineageSchemaValidator();
        semantics = new LineageSemanticValidator();
        adapter = new LineageDocumentConverter(parser, schema, semantics);
    }

    @Test
    public void testStandardDocumentIsParsedAndSemanticIssuesAreRetained() {
        String json =
                """
                {
                  "schema_version":"1.0",
                  "dataset_id":"east-a",
                  "script_name":"a.sql",
                  "metadata":{"business_line":"east", "nullable":null},
                  "derivations":[
                    {
                      "target":"S.OUT::C",
                      "sources":[
                        {"kind":"column","ref":"S.OUT::C","path":"p-1"},
                        {"kind":"constant","value":"01","path":"p-2"}
                      ],
                      "transform_logic":{
                        "p":{"expression":"C"},
                        "unused":{"expression":"X"}
                      },
                      "metadata":{"x":null}
                    },
                    {
                      "target":"S.OUT::C",
                      "sources":[],
                      "transform_logic":{"q":{"expression":"1"}}
                    }
                  ]
                }
                """;
        NormalizedDocument result = adapter.parseAndNormalize(json, "a.json", BusinessLine.STD);
        Assert.assertEquals("east-a", result.document().datasetId());
        Assert.assertEquals(
                BusinessLine.EAST, result.document().businessLine(result.requestedLine()));
        Assert.assertEquals(2, result.document().derivations().size());
        Assert.assertNull(result.document().metadata().get("nullable"));
        Assert.assertNull(result.document().derivations().get(0).metadata().get("x"));
        Assert.assertTrue(
                result.issues().stream().anyMatch(issue -> "SELF_DEPENDENCY".equals(issue.code())));
        Assert.assertTrue(
                result.issues().stream().anyMatch(issue -> "UNUSED_LOGIC".equals(issue.code())));
        Assert.assertTrue(
                result.issues().stream().anyMatch(issue -> "EMPTY_SOURCES".equals(issue.code())));
        Assert.assertTrue(
                result.issues().stream()
                        .anyMatch(issue -> "MULTIPLE_DERIVATIONS".equals(issue.code())));
    }

    @Test
    public void testLegacyDocumentNormalizesColumnsConstantsAndSummaryWarnings() {
        String json =
                """
                {
                  "script_name":"legacy.sql",
                  "sources":["WRONG::SOURCE"],
                  "targets":["S.OUT::OTHER"],
                  "derivations":[{
                    "target":"S.OUT::C",
                    "sources":["<path-1>S.IN::A","<path-2>CONST:固定值"],
                    "transform_logic":{"path-1":{"expression":"A"},"path-2":{"expression":"'固定值'"}}
                  }]
                }
                """;
        NormalizedDocument result =
                adapter.parseAndNormalize(json, "dir\\legacy.json", BusinessLine.YBT);
        Assert.assertEquals("legacy:dir/legacy.json", result.document().datasetId());
        Assert.assertEquals("legacy", result.document().metadata().get("format"));
        Assert.assertEquals(
                "S.IN::A", result.document().derivations().get(0).sources().get(0).ref());
        Assert.assertEquals("固定值", result.document().derivations().get(0).sources().get(1).value());
        Assert.assertEquals(
                2,
                result.issues().stream()
                        .filter(issue -> "SUMMARY_MISMATCH".equals(issue.code()))
                        .count());
    }

    @Test
    public void testInvalidJsonAndSchemaReturnStructuredErrors() {
        try {
            adapter.parseAndNormalize(
                    "{\"schema_version\":\"1.0\"}", "bad.json", BusinessLine.EAST);
            Assert.fail("Expected schema failure");
        } catch (LineageDataValidationException exception) {
            Assert.assertTrue(
                    exception.getIssues().stream()
                            .allMatch(issue -> "SCHEMA_ERROR".equals(issue.code())));
            Assert.assertTrue(exception.getIssues().size() <= 50);
        }
    }
}
