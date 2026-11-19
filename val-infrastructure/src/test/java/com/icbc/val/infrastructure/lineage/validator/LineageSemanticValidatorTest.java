package com.icbc.val.infrastructure.lineage.validator;

import com.icbc.val.domain.model.lineage.Derivation;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LineageSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Assert;
import org.junit.Test;

public class LineageSemanticValidatorTest {
    private final LineageSemanticValidator semantics = new LineageSemanticValidator();

    @Test
    public void testResolveLogicPathPrefersExactThenNearestParent() {
        Map<String, Map<String, Object>> logic = Map.of("p", Map.of(), "p-1", Map.of());
        Assert.assertEquals("p-1", semantics.resolveLogicPath(logic, "p-1"));
        Assert.assertEquals("p-1", semantics.resolveLogicPath(logic, "p-1-2"));
        Assert.assertEquals("p-1", semantics.resolveLogicPath(logic, "p-1-2-3"));
        Assert.assertEquals("p", semantics.resolveLogicPath(logic, "p-10"));
        Assert.assertNull(semantics.resolveLogicPath(logic, "missing"));
        Assert.assertNull(semantics.resolveLogicPath(logic, "missing-1"));
        Assert.assertNull(semantics.resolveLogicPath(Map.of(), "p"));
        Assert.assertNull(semantics.resolveLogicPath(null, "p"));
        Assert.assertNull(semantics.resolveLogicPath(logic, null));
    }

    @Test
    public void testNeedsSourceReviewOnlyWhenLogicExistsWithoutSources() {
        Derivation empty = new Derivation("S.T::C", List.of(), Map.of(), Map.of());
        Assert.assertFalse(semantics.needsSourceReview(empty));
        Assert.assertTrue(
                semantics.needsSourceReview(
                        new Derivation("S.T::C", List.of(), Map.of("p", Map.of()), Map.of())));
        Assert.assertFalse(
                semantics.needsSourceReview(
                        new Derivation(
                                "S.T::C",
                                List.of(LineageSource.column("S.INPUT::C", "p")),
                                Map.of("p", Map.of()),
                                Map.of())));
        Assert.assertFalse(
                semantics.needsSourceReview(
                        new Derivation(
                                "S.T::C",
                                List.of(LineageSource.constant("1", "p")),
                                Map.of(),
                                Map.of())));
    }

    @Test
    public void testEmptySourceIssueReportsSeverityLocationAndDownstreamCount() {
        Assert.assertEquals(
                LineageIssue.of(
                                "EMPTY_SOURCES",
                                "字段有加工逻辑但没有来源，请核查逻辑与来源。",
                                "d",
                                "/derivations/3",
                                LineageIssue.Severity.INFO)
                        .with("target", "S.T::C")
                        .with("downstream_count", 0),
                semantics.emptySourceIssue("d", 3, "S.T::C", 0));
        Assert.assertEquals(
                LineageIssue.of(
                                "EMPTY_SOURCES_USED",
                                "字段有加工逻辑但没有来源，且已被其他字段直接引用。",
                                "d",
                                "/derivations/3",
                                LineageIssue.Severity.WARNING)
                        .with("target", "S.T::C")
                        .with("downstream_count", 2),
                semantics.emptySourceIssue("d", 3, "S.T::C", 2));
    }

    @Test
    public void testValidateAcceptsEmptyDocumentAndMatchedColumnAndConstantSources() {
        Assert.assertTrue(
                semantics
                        .validate(
                                new LineageDocumentDO("1.0", "empty", "a.sql", List.of(), Map.of()))
                        .isEmpty());
        Derivation empty = new Derivation("S.T::EMPTY", List.of(), Map.of(), Map.of());
        Derivation matched =
                new Derivation(
                        "S.T::C",
                        List.of(
                                LineageSource.column("S.INPUT::C", "p-1-2"),
                                LineageSource.constant("1", "p")),
                        Map.of("p", Map.of(), "p-1", Map.of()),
                        Map.of());
        LineageDocumentDO document =
                new LineageDocumentDO("1.0", "d", "a.sql", List.of(empty, matched), Map.of());
        Assert.assertTrue(semantics.validate(document).isEmpty());
    }

    @Test
    public void testValidateReportsMissingLogicAndSelfDependencyAtCorrectLocations() {
        Derivation empty = new Derivation("S.T::OTHER", List.of(), Map.of(), Map.of());
        Derivation suspect =
                new Derivation(
                        "S.T::C",
                        List.of(
                                LineageSource.column("S.INPUT::C", "missing"),
                                LineageSource.column("s.t::c", "self")),
                        Map.of("self", Map.of()),
                        Map.of());
        var document =
                new LineageDocumentDO("1.0", "d", "a.sql", List.of(empty, suspect), Map.of());
        Assert.assertEquals(
                List.of(
                        LineageIssue.of(
                                        "MISSING_LOGIC",
                                        "来源路径缺少转换逻辑：missing",
                                        "d",
                                        "/derivations/1/sources/0",
                                        LineageIssue.Severity.WARNING)
                                .with("target", "S.T::C"),
                        LineageIssue.of(
                                        "SELF_DEPENDENCY",
                                        "字段引用自身，保留该关系。",
                                        "d",
                                        "/derivations/1",
                                        LineageIssue.Severity.WARNING)
                                .with("target", "S.T::C")),
                semantics.validate(document));
    }

    @Test
    public void testValidateReportsEmptySourcesAndSortsUnusedLogic() {
        Map<String, Map<String, Object>> logic = new LinkedHashMap<>();
        logic.put("z", Map.of());
        logic.put("a", Map.of());
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "d",
                        "a.sql",
                        List.of(new Derivation("S.T::C", List.of(), logic, Map.of())),
                        Map.of());
        Assert.assertEquals(
                List.of(
                        LineageIssue.of(
                                        "EMPTY_SOURCES",
                                        "字段有加工逻辑但没有来源，请核查逻辑与来源。",
                                        "d",
                                        "/derivations/0",
                                        LineageIssue.Severity.INFO)
                                .with("target", "S.T::C")
                                .with("downstream_count", 0),
                        LineageIssue.of(
                                        "UNUSED_LOGIC",
                                        "转换逻辑路径未被来源引用：a",
                                        "d",
                                        "/derivations/0",
                                        LineageIssue.Severity.WARNING)
                                .with("target", "S.T::C"),
                        LineageIssue.of(
                                        "UNUSED_LOGIC",
                                        "转换逻辑路径未被来源引用：z",
                                        "d",
                                        "/derivations/0",
                                        LineageIssue.Severity.WARNING)
                                .with("target", "S.T::C")),
                semantics.validate(document));
    }

    @Test
    public void testValidateGroupsDuplicateTargetsIgnoringCase() {
        var document =
                new LineageDocumentDO(
                        "1.0",
                        "d",
                        "a.sql",
                        List.of(
                                new Derivation("s.t::c", List.of(), Map.of(), Map.of()),
                                new Derivation("S.T::C", List.of(), Map.of(), Map.of()),
                                new Derivation("S.T::OTHER", List.of(), Map.of(), Map.of())),
                        Map.of());
        Assert.assertEquals(
                List.of(
                        LineageIssue.of(
                                        "MULTIPLE_DERIVATIONS",
                                        "同一文档包含多条字段派生记录。",
                                        "d",
                                        "",
                                        LineageIssue.Severity.INFO)
                                .with("target", "S.T::C")
                                .with("count", 2)),
                semantics.validate(document));
    }
}
