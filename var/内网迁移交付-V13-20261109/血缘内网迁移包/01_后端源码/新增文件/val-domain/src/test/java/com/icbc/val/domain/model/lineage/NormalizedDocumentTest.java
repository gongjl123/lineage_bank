package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class NormalizedDocumentTest {

    @Test
    public void testConstructorWithIssueListCopy() throws Exception {
        var derivation =
                new Derivation(
                        "S.O::C", List.of(LineageSource.column("S.T::C", "p")), Map.of(), Map.of());
        LineageDocumentDO document =
                new LineageDocumentDO(
                        "1.0", "d", "a.sql", List.of(derivation), Map.of("business_line", "std"));
        LineageIssue issue =
                LineageIssue.of("X", "message", "d", "/", LineageIssue.Severity.WARNING)
                        .with("target", "S.O::C");
        List<LineageIssue> normalizedIssues = new ArrayList<>(List.of(issue));
        NormalizedDocument normalized =
                new NormalizedDocument(
                        "a.json",
                        BusinessLine.EAST,
                        new ObjectMapper().createObjectNode(),
                        document,
                        normalizedIssues);
        normalizedIssues.clear();
        Assert.assertEquals("a.json", normalized.filename());
        Assert.assertEquals(BusinessLine.EAST, normalized.requestedLine());
        Assert.assertTrue(normalized.original().isObject());
        Assert.assertEquals(document, normalized.document());
        Assert.assertEquals(List.of(issue), normalized.issues());
    }
}
