package com.icbc.val.domain.model.lineage;

import org.junit.Assert;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

public class LineageIssueTest {

    @Test
    public void testOfWithAllFieldsAndEmptyData() {
        LineageIssue issue =
                LineageIssue.of("X", "message", "d", "/", LineageIssue.Severity.WARNING);

        Assert.assertEquals("X", issue.code());
        Assert.assertEquals("message", issue.message());
        Assert.assertEquals("d", issue.document());
        Assert.assertEquals("/", issue.location());
        Assert.assertEquals(LineageIssue.Severity.WARNING, issue.severity());
        Assert.assertTrue(issue.data().isEmpty());
    }

    @Test
    public void testWithWithLocationSeverityAndTarget() {
        LineageIssue original =
                LineageIssue.of("X", "message", "d", "/", LineageIssue.Severity.WARNING);
        LineageIssue issue = original.with("target", "S.O::C");
        LineageIssue replaced = issue.with("target", "S.O::D").with("count", 2);

        Assert.assertNotSame(original, issue);
        Assert.assertTrue(original.data().isEmpty());
        Assert.assertEquals(Map.of("target", "S.O::C"), issue.data());
        Assert.assertEquals(Map.of("target", "S.O::D", "count", 2), replaced.data());
        Assert.assertEquals("X", replaced.code());
        Assert.assertEquals("message", replaced.message());
        Assert.assertEquals("d", replaced.document());
        Assert.assertEquals("/", replaced.location());
        Assert.assertEquals(LineageIssue.Severity.WARNING, replaced.severity());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> replaced.data().put("extra", 1));
    }

    @Test
    public void testConstructorWithDefensiveCopyAndReadOnlyData() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("target", "S.O::C");
        LineageIssue issue =
                new LineageIssue("X", "message", "d", "/", LineageIssue.Severity.ERROR, input);

        input.put("target", "changed");
        input.put("extra", 1);

        Assert.assertEquals(Map.of("target", "S.O::C"), issue.data());
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> issue.data().put("target", "changed"));
        Assert.assertThrows(
                UnsupportedOperationException.class, () -> issue.data().remove("target"));
    }

    @Test
    public void testDisplayRecordWithAllFieldsAndSeverityNames() {
        LineageIssue.Severity[] severities = {
            LineageIssue.Severity.INFO, LineageIssue.Severity.WARNING, LineageIssue.Severity.ERROR
        };
        String[] names = {"info", "warning", "error"};
        for (int i = 0; i < severities.length; i++) {
            LineageIssue issue =
                    LineageIssue.of("X", "message", "d", "/", severities[i])
                            .with("target", "S.O::C");

            Map<String, Object> row = issue.displayRecord();

            Assert.assertEquals(
                    Map.of(
                            "code",
                            "X",
                            "message",
                            "message",
                            "document",
                            "d",
                            "location",
                            "/",
                            "severity",
                            names[i],
                            "data",
                            Map.of("target", "S.O::C")),
                    row);
            row.put("code", "changed");
            Assert.assertEquals("X", issue.code());
            Assert.assertEquals("X", issue.displayRecord().get("code"));
        }
    }

    @Test
    public void testRecordWithEqualValuesAndDifferentData() {
        LineageIssue issue =
                LineageIssue.of("X", "message", "d", "/", LineageIssue.Severity.WARNING)
                        .with("target", "S.O::C");
        LineageIssue equal =
                new LineageIssue(
                        "X",
                        "message",
                        "d",
                        "/",
                        LineageIssue.Severity.WARNING,
                        Map.of("target", "S.O::C"));

        Assert.assertEquals(issue, equal);
        Assert.assertEquals(issue.hashCode(), equal.hashCode());
        Assert.assertNotEquals(issue, issue.with("target", "S.O::D"));
        Assert.assertTrue(issue.toString().contains("S.O::C"));
    }
}
