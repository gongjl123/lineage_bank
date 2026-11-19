package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

public class LineagePublicationIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private LineageRepositoryImpl actual;
    private LineageRepository transport;
    private LineageReadRepositoryImpl reads;
    private SQLiteDataSource source;
    private Path work;

    private LineageDocumentConverter adapter() {
        return new LineageDocumentConverter(
                new LineageJsonParser(),
                new LineageSchemaValidator(),
                new LineageSemanticValidator());
    }

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
        }
        actual = LineageLocalStorage.open(source, "sqlite", "");
        transport = mock(LineageRepository.class, delegatesTo(actual));
        var seed =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        try (var input = getClass().getResourceAsStream("/business-scope.json")) {
            seed.importFiles(
                    List.of(
                            new ImportFile(
                                    BusinessLine.EAST,
                                    "scope.json",
                                    new String(input.readAllBytes(), StandardCharsets.UTF_8))),
                    false);
        }
        QueryProjectionFixture.prepare(source, seed);
        reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        work = temporary.newFolder().toPath();
        clearInvocations(transport);
    }

    @After
    public void close() {
        actual.close();
    }

    private LineageServiceImpl start(LineagePublicationLimitsDO limits) {
        var service =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        "on-demand",
                        reads,
                        limits);
        return service;
    }

    private ImportFile added() {
        return new ImportFile(
                BusinessLine.EAST,
                "added.json",
                """
        {"schema_version":"1.0","dataset_id":"added","script_name":"added.sql","derivations":[
        {"target":"S.ADDED::X","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],"transform_logic":{}}]}
        """);
    }

    private void released(LineageServiceImpl service) throws Exception {
        assertNull(service.snapshot().raw());
        assertNull(service.snapshot().mapped());
        assertTrue(service.snapshot().documents().isEmpty());
        try (var files = Files.list(work)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    public void testImportsNoChangesDeletionReassignmentCatalogAndRollbackReleaseResidentState()
            throws Exception {
        var service = start(LineagePublicationLimitsDO.defaults());
        assertEquals(Long.valueOf(1), service.importFiles(List.of(added()), true).added());
        released(service);
        var report = service.importFiles(List.of(added()), false);
        assertEquals(Long.valueOf(1), report.added());
        assertFalse(report.stats().namespaces().isEmpty());
        released(service);
        assertEquals(Long.valueOf(1), service.importFiles(List.of(added()), false).unchanged());
        released(service);
        var row =
                actual.loadDocuments().stream()
                        .filter(d -> "east:added".equals(d.id()))
                        .findFirst()
                        .orElseThrow();
        var selected = List.of(new LineageDocumentSelectionParam(row.id(), row.hash()));
        var preview = service.previewReassignment(selected, BusinessLine.YBT);
        service.reassign(selected, BusinessLine.YBT, preview.previewToken());
        released(service);
        var patch =
                Map.<String, Object>of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.ODS", "target", "S.ORG")));
        var catalog = service.previewCatalog(patch);
        assertTrue(service.publishCatalog(patch, catalog.previewToken()).changed());
        released(service);
        assertEquals(
                Long.valueOf(1),
                service.deleteDocuments(new LineageDocumentIds(List.of("ybt:added"))).changed());
        released(service);
        var rollback =
                new LineageServiceImpl(
                        actual,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty());
        var query =
                new LineageQueryServiceImpl(
                        service, reads, false, false, false, false, "on-demand");
        for (String view : List.of("raw", "mapped")) {
            assertEquals(
                    json.valueToTree(new LineageQueryServiceImpl(rollback).stats(view)),
                    json.valueToTree(query.stats(view)));
        }
        verify(transport, atLeast(5)).loadForPublication(any(), any());
        verify(transport, never()).visitForPublication(any(), any(), any());
    }

    @Test
    public void testNamespacesStatisticsRemainUsableAfterPublicationCompletes() throws Exception {
        var service = start(LineagePublicationLimitsDO.defaults());
        List<Map<String, Object>> definitions = new ArrayList<>();
        List<String> namespaces = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String namespace = String.format(Locale.ROOT, "NS%02d", i);
            namespaces.add(namespace);
            definitions.add(
                    Map.of(
                            "target",
                            namespace + ".TARGET::ID",
                            "sources",
                            List.of(Map.of("kind", "column", "ref", "S.ORG::X", "path", "p")),
                            "transform_logic",
                            Map.of()));
        }
        var file =
                new ImportFile(
                        BusinessLine.EAST,
                        "namespaces.json",
                        json.writeValueAsString(
                                Map.of(
                                        "schema_version",
                                        "1.0",
                                        "dataset_id",
                                        "namespaces",
                                        "script_name",
                                        "namespaces.sql",
                                        "derivations",
                                        definitions)));
        var published = service.importFiles(List.of(file), false);
        released(service);
        assertTrue(published.stats().namespaces().containsAll(namespaces));
        assertEquals(
                published.stats().namespaces().stream().sorted().toList(),
                published.stats().namespaces());
        assertTrue(json.valueToTree(published).path("stats").path("namespaces").size() > 16);
        var preview = service.importFiles(List.of(file), true);
        released(service);
        assertTrue(preview.stats().namespaces().containsAll(namespaces));
        var query =
                new LineageQueryServiceImpl(
                        service, reads, false, false, false, false, "on-demand");
        assertEquals(published.stats().namespaces(), query.stats("mapped").namespaces());
    }

    @Test
    public void testEmptyInputsKeepExistingDocumentsAndThePublishedVersion() throws Exception {
        var service = start(LineagePublicationLimitsDO.defaults());
        var before = actual.revision();
        var original = actual.loadDocuments().get(0);
        var input =
                List.of(
                        new ImportFile(BusinessLine.EAST, "zero.json", ""),
                        new ImportFile(BusinessLine.EAST, "spaces.json", " \t\r\n"),
                        new ImportFile(BusinessLine.EAST, "bom.json", "\uFEFF"),
                        new ImportFile(BusinessLine.EAST, "scope.json", "\uFEFF \t\r\n"));
        for (boolean dry : List.of(true, false)) {
            List<ImportProgress> progress = new ArrayList<>();
            var result = service.importFiles(input, dry, progress::add);
            released(service);
            assertEquals(Long.valueOf(4), result.skippedEmpty());
            assertEquals(
                    List.of("zero.json", "spaces.json", "bom.json", "scope.json"),
                    result.skippedEmptyFiles());
            assertEquals(Long.valueOf(0), result.changed());
            assertFalse(result.graphRebuilt());
            assertEquals(before, actual.revision());
            assertEquals(1, actual.loadDocuments().size());
            assertEquals(original.hash(), actual.loadDocuments().get(0).hash());
            assertEquals(
                    4, progress.stream().filter(item -> "已跳过空文件".equals(item.message())).count());
            var wire = json.valueToTree(result);
            assertEquals(4, wire.path("skippedEmpty").asInt());
            assertTrue(wire.has("skippedEmptyFiles"));
            var stored =
                    com.icbc.val.app.api.impl.lineage.converter.LineageJobResultPersistence.toMap(
                            result);
            assertEquals(4, ((Number) stored.get("skipped_empty")).intValue());
            assertEquals(
                    result.skippedEmptyFiles(),
                    com.icbc.val.app.api.impl.lineage.converter.LineageResponseConverter
                            .writeResult(stored)
                            .skippedEmptyFiles());
        }
    }

    @Test
    public void testMixedEmptyFilesImportNormallyAndNonemptyInvalidJsonStillRollsBack()
            throws Exception {
        var service = start(LineagePublicationLimitsDO.defaults());
        var empty = new ImportFile(BusinessLine.EAST, "empty.json", "\uFEFF \r\n");
        var input = List.of(empty, added());
        var preview = service.importFiles(input, true);
        released(service);
        assertEquals(Long.valueOf(1), preview.added());
        assertEquals(Long.valueOf(1), preview.skippedEmpty());
        assertEquals(1, actual.loadDocuments().size());
        var published = service.importFiles(input, false);
        released(service);
        assertEquals(Long.valueOf(1), published.added());
        assertEquals(Long.valueOf(1), published.skippedEmpty());
        assertEquals(2, actual.loadDocuments().size());
        var before = actual.revision();
        for (String invalid : List.of("{broken", "{}", "[]", "null")) {
            assertThrows(
                    com.icbc.val.common.exception.LineageDataValidationException.class,
                    () ->
                            service.importFiles(
                                    List.of(
                                            empty,
                                            added(),
                                            new ImportFile(
                                                    BusinessLine.EAST, "invalid.json", invalid)),
                                    false));
            assertEquals(before, actual.revision());
            assertEquals(2, actual.loadDocuments().size());
            released(service);
        }
    }

    @Test
    public void testSourcePreflightAndCandidateQuotaFailuresKeepTheCommittedVersion()
            throws Exception {
        var before = actual.revision();
        var rejected = start(new LineagePublicationLimitsDO(1, 536870912, 500000, 2000000, 300));
        assertThrows(
                LineagePublicationLimitException.class,
                () -> rejected.importFiles(List.of(added()), false));
        assertEquals(before, actual.revision());
        released(rejected);
        assertEquals(1, actual.loadDocuments().size());
        var preflight = start(new LineagePublicationLimitsDO(5000, 1, 500000, 2000000, 300));
        assertThrows(
                LineagePublicationLimitException.class,
                () -> preflight.importFiles(List.of(added()), false));
        assertEquals(before, actual.revision());
        released(preflight);
    }

    @Test
    public void testLegacyPreviewUsesBoundedPreparationBeyondTheOrdinaryQueryBudget()
            throws Exception {
        List<ImportFile> files = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            files.add(
                    new ImportFile(
                            BusinessLine.EAST,
                            "added-" + i + ".json",
                            added().readContent().replace("added", "added-" + i)));
        }
        var seed =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        "on-demand",
                        reads,
                        LineagePublicationLimitsDO.defaults());
        seed.importFiles(files, false);
        reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16384, 30));
        var before = actual.revision();
        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadLimitException.class,
                () ->
                        reads.read(
                                before,
                                session -> {
                                    for (int i = 0; i < 64; i++) {
                                        session.storedDocuments(List.of("east:added-" + i));
                                    }
                                    return null;
                                }));
        var service =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        "on-demand",
                        reads,
                        LineagePublicationLimitsDO.defaults());
        var changed =
                files.stream()
                        .map(
                                file -> {
                                    try {
                                        return new ImportFile(
                                                file.line(),
                                                file.filename(),
                                                file.readContent()
                                                        .replace(
                                                                "\"path\":\"p\"",
                                                                "\"path\":\"changed\""));
                                    } catch (java.io.IOException failure) {
                                        throw new java.io.UncheckedIOException(failure);
                                    }
                                })
                        .toList();
        clearInvocations(transport);
        var preview = service.importFiles(changed, true);
        released(service);
        assertEquals(Long.valueOf(64), preview.updated());
        assertEquals(before, actual.revision());
        verify(transport, never()).loadForPublication(any(), any());
        var published = service.importFiles(changed, false);
        released(service);
        assertEquals(Long.valueOf(64), published.updated());
        verify(transport, times(1)).loadForPublication(any(), any());
        verify(transport, never()).visitForPublication(any(), any(), any());
        // The wider preview read allowance must not relax ordinary query limits.
        assertThrows(
                com.icbc.val.domain.model.lineage.exception.LineageReadLimitException.class,
                () ->
                        reads.read(
                                actual.revision(),
                                session -> {
                                    for (int i = 0; i < 64; i++) {
                                        session.storedDocuments(List.of("east:added-" + i));
                                    }
                                    return null;
                                }));
        var bounded =
                new LineageServiceImpl(
                        transport,
                        adapter(),
                        new DruidValueLineageDecider(),
                        TableNameMapper.empty(),
                        NameDictionary.empty(),
                        "on-demand",
                        reads,
                        new LineagePublicationLimitsDO(1, 536870912, 500000, 2000000, 300));
        var committed = actual.revision();
        assertThrows(
                LineagePublicationLimitException.class, () -> bounded.importFiles(files, true));
        assertEquals(committed, actual.revision());
        released(bounded);
    }

    @Test
    public void testCandidateReplacementsReuseSizeMetadataAndRejectOversizedPublication()
            throws Exception {
        var input =
                actual.loadForPublication(actual.revision(), LineagePublicationLimitsDO.defaults());
        var row = input.state().documents().get(0);
        {
            var budget =
                    new LineagePublicationBudget(
                            new LineagePublicationLimitsDO(1, 536870912, 500000, 2000000, 300),
                            System::nanoTime);
            budget.loaded(input);
            var candidate = budget.workingCopy(Map.of(row.id(), row));
            assertTrue(candidate.containsKey(row.id()));
            var replacement =
                    new LineageStoredDocumentDO(
                            row.id(),
                            row.line(),
                            row.filename(),
                            row.hash() + "updated",
                            row.original(),
                            row.normalized(),
                            row.issues(),
                            row.updatedAt());
            candidate.put(row.id(), replacement);
            candidate.put(row.id(), replacement);
            budget.candidate(candidate);
            var extra =
                    replacement.relocated(
                            "extra", row.line(), row.normalized(), row.issues(), row.updatedAt());
            candidate.put("extra", extra);
            assertThrows(LineagePublicationLimitException.class, () -> budget.candidate(candidate));
            candidate.remove("extra");
            assertEquals(1, candidate.size());
            assertFalse(candidate.containsKey("extra"));
            assertEquals(replacement, candidate.remove(row.id()));
            assertTrue(candidate.isEmpty());
        }
        assertEquals(input.state().revision(), actual.revision());
    }
}
