package com.icbc.val.infrastructure.lineage.validator;

import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LineageSchemaValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final LineageSchemaValidator validator = new LineageSchemaValidator();

    @Test
    public void testStandardDefinitionsAndBothSourceAlternatives() throws Exception {
        JsonNode data =
                mapper.readTree(
                        """
                {"schema_version":"1.0","dataset_id":"east-a","script_name":"a.sql",
                 "derivations":[{"target":"S.OUT::C","sources":[
                   {"kind":"column","ref":"S.IN::A","path":"p"},
                   {"kind":"constant","value":"01","path":"q"}],"transform_logic":{}}]}
                """);
        Assert.assertTrue("合法的字段来源和常量来源应通过校验", errors(data, true).isEmpty());
    }

    @Test
    public void testNestedReferenceIsStillValidatedAndKeepsLegacyPath() throws Exception {
        JsonNode data =
                mapper.readTree(
                        """
                {"schema_version":"1.0","dataset_id":"east-a","script_name":"a.sql",
                 "derivations":[{"target":"S.OUT::C","sources":[
                   {"kind":"column","ref":"invalid","path":"p"}],"transform_logic":{}}]}
                """);
        List<LineageIssue> issues = errors(data, true);
        Assert.assertTrue(
                issues.stream()
                        .anyMatch(
                                issue ->
                                        "$.derivations[0].sources[0].ref"
                                                .equals(issue.location())));
        Assert.assertTrue(
                issues.stream()
                        .allMatch(
                                issue ->
                                        "SCHEMA_ERROR".equals(issue.code())
                                                && "bad.json".equals(issue.document())
                                                && issue.severity() == LineageIssue.Severity.ERROR
                                                && issue.message()
                                                        .startsWith(issue.location() + ": ")));
    }

    @Test
    public void testSourceAlternativesAndAdditionalPropertiesRemainStrict() throws Exception {
        JsonNode data =
                mapper.readTree(
                        """
                {"schema_version":"1.0","dataset_id":"east-a","script_name":"a.sql",
                 "derivations":[{"target":"S.OUT::C","sources":[
                   {"kind":"constant","ref":"S.IN::A","value":"01","path":"p"}],
                   "transform_logic":{}}]}
                """);
        Assert.assertFalse(errors(data, true).isEmpty());
        ObjectNode legacy =
                (ObjectNode) mapper.readTree("{\"script_name\":\"a.sql\",\"derivations\":[]}");
        validator.validate(legacy, false, "a.json");
        legacy.put("unexpected", true);
        Assert.assertFalse(errors(legacy, false).isEmpty());
    }

    @Test
    public void testErrorCountOrderAndMessageLengthRemainBounded() {
        ObjectNode data = mapper.createObjectNode();
        for (int i = 0; i < 70; i++) {
            data.put("unexpected_" + i + "x".repeat(700), true);
        }
        List<LineageIssue> issues = errors(data, true);
        Assert.assertEquals(50, issues.size());
        Assert.assertEquals(issues, errors(data, true));
        Assert.assertTrue(issues.stream().allMatch(issue -> issue.message().length() <= 600));
        Assert.assertTrue(issues.stream().anyMatch(issue -> issue.message().length() == 600));
    }

    private List<LineageIssue> errors(JsonNode data, boolean standard) {
        try {
            validator.validate(data, standard, "bad.json");
            return List.of();
        } catch (LineageDataValidationException exception) {
            return exception.getIssues();
        }
    }
}
