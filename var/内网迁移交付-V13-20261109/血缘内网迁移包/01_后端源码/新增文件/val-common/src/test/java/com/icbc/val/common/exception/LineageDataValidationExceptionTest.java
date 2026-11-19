package com.icbc.val.common.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.LineageIssue;
import org.junit.Test;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class LineageDataValidationExceptionTest {
    @Test
    public void testPreservesIssueDetailsAndHostBusinessExceptionContract() {
        var issue =
                LineageIssue.of(
                        "INVALID", "message", "sample.json", "/", LineageIssue.Severity.ERROR);
        var exception = new LineageDataValidationException(List.of(issue));
        Assert.assertTrue(exception instanceof BizException);
        Assert.assertEquals("message", exception.getMessage());
        Assert.assertEquals(List.of(issue), exception.getIssues());
        Assert.assertEquals(
                "Invalid lineage data", new LineageDataValidationException(List.of()).getMessage());
    }
}
