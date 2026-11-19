package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

@RunWith(MockitoJUnitRunner.class)
public class ImportConflictResolverTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String CONTENT =
            """
        {"schema_version":"1.0","dataset_id":"incoming","script_name":"job.sql","derivations":[
        {"target":"S.T::X","sources":[],"transform_logic":{}}]}
        """;

    private NormalizedDocument normalized() {
        return new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator())
                .parseAndNormalize(CONTENT, "job.json", BusinessLine.EAST);
    }

    private LineageStoredDocumentDO row(String id, String line, String filename) throws Exception {
        return new LineageStoredDocumentDO(
                id,
                line,
                filename,
                "old",
                new ObjectMapper().readTree("{}"),
                normalized().document(),
                List.of(),
                Instant.EPOCH);
    }

    @Test
    public void testExplicitUpdateAndSkipNeverIterateUnrelatedPayloads() throws Exception {
        var target = row("old", "east", "saved/JOB.JSON");
        Map<String, LineageStoredDocumentDO> exact =
                new AbstractMap<>() {
                    @Override
                    public Set<Entry<String, LineageStoredDocumentDO>> entrySet() {
                        throw new AssertionError("Unrelated payload scan");
                    }

                    @Override
                    public LineageStoredDocumentDO get(Object id) {
                        return target.id().equals(id) ? target : null;
                    }
                };
        String hash = LineageDigestUtils.sha256(CONTENT);
        var resolver = new ImportConflictResolver();
        var index = new ImportConflictResolver.Index(exact);
        index.changed(null, target);
        var update =
                new ImportFile(
                        BusinessLine.EAST,
                        "moved/job.json",
                        CONTENT,
                        null,
                        null,
                        new ImportDecision("update", "old", "old", hash));
        Assert.assertEquals(
                "old",
                resolver.resolve(update, normalized(), hash, "native", exact, Set.of("old"), index)
                        .id());
        var skip =
                new ImportFile(
                        BusinessLine.EAST,
                        "job.json",
                        CONTENT,
                        null,
                        null,
                        new ImportDecision("skip", null, null, hash));
        Assert.assertTrue(
                resolver.resolve(skip, normalized(), hash, "native", exact, Set.of("old"), index)
                        .skip());
        var renamed =
                new ImportFile(
                        BusinessLine.EAST, "other.json", CONTENT, null, null, update.decision());
        Assert.assertThrows(
                LineageDataValidationException.class,
                () ->
                        resolver.resolve(
                                renamed,
                                normalized(),
                                hash,
                                "native",
                                exact,
                                Set.of("old"),
                                index));
        Assert.assertEquals(
                "old",
                resolver.resolve(renamed, normalized(), hash, "old", exact, Set.of("old"), index)
                        .id());
    }

    @Test
    public void testNameIndexIsBuiltOnceTracksBatchChangesAndAdmitsCandidateCountBeforeLoading()
            throws Exception {
        var scans = new AtomicInteger();
        Map<String, LineageStoredDocumentDO> proposed =
                new LinkedHashMap<>() {
                    @Override
                    public Collection<LineageStoredDocumentDO> values() {
                        scans.incrementAndGet();
                        return super.values();
                    }
                };
        var first = row("east:a", "east", "old/job.json");
        var other = row("ybt:b", "ybt", "old/job.json");
        proposed.put(first.id(), first);
        proposed.put(other.id(), other);
        var index = new ImportConflictResolver.Index(proposed);
        var file =
                new ImportFile(
                        BusinessLine.EAST,
                        "new/JOB.JSON",
                        CONTENT,
                        null,
                        null,
                        new ImportDecision("review", null, null, null));
        {
            Assert.assertEquals(List.of(first), index.matches(file, "native"));
            Assert.assertEquals(1, scans.get());
            var renamed = row(first.id(), "east", "renamed/other.json");
            proposed.put(renamed.id(), renamed);
            index.changed(first, renamed);
            Assert.assertTrue(index.matches(file, "native").isEmpty());
            Assert.assertEquals(List.of(renamed), index.matches(file, first.id()));
            var added = row("east:c", "east", "current/job.json");
            proposed.put(added.id(), added);
            index.changed(null, added);
            var result =
                    new ImportConflictResolver()
                            .resolve(
                                    file,
                                    normalized(),
                                    LineageDigestUtils.sha256(CONTENT),
                                    "native",
                                    proposed,
                                    Set.of(first.id()),
                                    index);
            Assert.assertNotNull(result.conflict());
            Assert.assertEquals(1, ((List<?>) result.conflict().get("candidates")).size());
            proposed.remove(renamed.id());
            index.changed(renamed, null);
            Assert.assertTrue(
                    index.matches(
                                    new ImportFile(BusinessLine.EAST, "other.json", CONTENT),
                                    "native")
                            .isEmpty());
            for (int i = 0; i < 201; i++) {
                var row = row("many:" + i, "east", "p/many.json");
                proposed.put(row.id(), row);
                index.changed(null, row);
            }
            Assert.assertThrows(
                    LineagePublicationLimitException.class,
                    () ->
                            index.matches(
                                    new ImportFile(BusinessLine.EAST, "many.json", CONTENT),
                                    "native"));
            Assert.assertEquals(1, scans.get());
        }
    }
}
