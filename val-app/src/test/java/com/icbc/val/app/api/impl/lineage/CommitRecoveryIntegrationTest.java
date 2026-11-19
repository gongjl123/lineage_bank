package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

public class CommitRecoveryIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private SQLiteDataSource source;

    private LineageRepositoryImpl repository() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                source, "sqlite", "");
    }

    private LineageServiceImpl store(LineageRepository repository) {
        return new LineageServiceImpl(
                repository,
                new LineageDocumentConverter(
                        new LineageJsonParser(),
                        new LineageSchemaValidator(),
                        new LineageSemanticValidator()),
                new DruidValueLineageDecider(),
                TableNameMapper.empty(),
                NameDictionary.empty());
    }

    private ImportFile file() {
        return new ImportFile(
                BusinessLine.EAST,
                "one.json",
                """
                {"schema_version":"1.0","dataset_id":"one","script_name":"one.sql","derivations":[
                 {"target":"S.OUT::ID","sources":[{"kind":"column","ref":"S.IN::ID","path":"p"}],
                  "transform_logic":{"p":{"expression":"S.IN.ID"}}}]}
                """);
    }

    @Test
    public void testLostCommitResponseIsConfirmedWithoutExecutingTheWriteAgain() throws Exception {
        LineageRepositoryImpl actual = repository();
        LineageRepository transport = mock(LineageRepository.class, delegatesTo(actual));
        doAnswer(
                        call -> {
                            actual.applyChanges(
                                    call.<java.util.List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO>>getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5));
                            throw new LineageStorageException(
                                    "commit response lost",
                                    new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .applyChanges(any(), any(), any(), any(), any(), any());
        try (LineageServiceImpl store = store(transport)) {
            assertEquals(1, wire(store.importFiles(List.of(file()), false)).get("added"));
            assertEquals(1, store.snapshot().documents().size());
            assertEquals(1, actual.revision().revision());
            assertEquals(0, wire(store.importFiles(List.of(file()), false)).get("changed"));
            assertEquals(1, actual.revision().revision());
        }
        verify(transport).applyChanges(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testUncertainTaskWaitsForReconciliationAndIsNotMarkedFailedOrRepeated()
            throws Exception {
        LineageRepositoryImpl actual = repository();
        LineageRepository transport = mock(LineageRepository.class, delegatesTo(actual));
        AtomicBoolean committed = new AtomicBoolean();
AtomicBoolean readable = new AtomicBoolean();

        doAnswer(
                        call -> {
                            actual.applyChanges(
                                    call.<java.util.List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO>>getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5));
                            committed.set(true);
                            throw new LineageStorageException(
                                    "commit response lost",
                                    new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .applyChanges(any(), any(), any(), any(), any(), any());
        doAnswer(
                        call -> {
                            if (committed.get() && !readable.get()) {
                                throw new LineageStorageException("publication lookup unavailable");
                            }
                            return actual.committedRevision(call.getArgument(0));
                        })
                .when(transport)
                .committedRevision(anyString());
        try (LineageServiceImpl store = store(transport);
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store)) {
            String id = jobs.submit(List.of(file()), false);
            for (int attempt = 0; attempt < 300; attempt++) {
                if ("reconciling".equals(actual.sharedRecord("jobs", id).data().get("status"))) {
                    break;
                }
                Thread.sleep(20);
            }
            assertEquals("reconciling", actual.sharedRecord("jobs", id).data().get("status"));
            assertEquals(1, actual.loadDocuments().size());
            readable.set(true);
            for (int attempt = 0; attempt < 500; attempt++) {
                jobs.recoverPending();
                if ("succeeded".equals(wire(jobs.get(id)).get("status"))) {
                    break;
                }
                Thread.sleep(20);
            }
            Map<String, Object> result = wire(jobs.get(id));
            assertEquals("succeeded", result.get("status"));
            assertTrue((Boolean) ((Map<?, ?>) result.get("result")).get("recovered"));
            assertEquals(1, actual.revision().revision());
            assertEquals(1, actual.loadDocuments().size());
        }
        verify(transport).applyChanges(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testMappedDocumentAndCatalogProjectionsSurviveLostCommitResponses()
            throws Exception {
        var actual = repository();
        LineageRepository transport = mock(LineageRepository.class, delegatesTo(actual));
        doAnswer(
                        call -> {
                            actual.applyChanges(
                                    call.<java.util.List<com.icbc.val.domain.model.lineage.LineageStoredDocumentDO>>getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4),
                                    call.getArgument(5),
                                    call.getArgument(6));
                            throw new LineageStorageException(
                                    "commit response lost",
                                    new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .applyChanges(org.mockito.ArgumentMatchers.anyList(), any(), any(), any(), any(), any(), any());
        doAnswer(
                        call -> {
                            actual.publishCatalog(
                                    call.getArgument(0),
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4));
                            throw new LineageStorageException(
                                    "catalog response lost",
                                    new java.sql.SQLRecoverableException("lost", "08006"));
                        })
                .when(transport)
                .publishCatalog(any(), anyString(), any(), any(), any());
        try (var store = store(transport)) {
            QueryProjectionFixture.prepare(source, store);
            assertEquals(1, wire(store.importFiles(List.of(file()), false)).get("added"));
            var patch =
                    Map.<String, Object>of(
                            "format_version",
                            1,
                            "mappings",
                            List.of(Map.of("source", "S.IN", "target", "S.BUS")));
            store.publishCatalog(patch, store.previewCatalog(patch).previewToken());
            assertEquals(2, actual.revision().revision());
            var reads =
                    new com.icbc.val.infrastructure.lineage.repository.impl
                            .LineageReadRepositoryImpl(
                            source,
                            com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                    source),
                            new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                    source),
                            "sqlite",
                            "",
                            "",
                            new LineageReadLimitsDO(1000, 1024 * 1024, 30));
            var queries = new LineageQueryServiceImpl(store, reads, true, true);
            assertEquals("table:S.BUS", queries.node("table:S.IN", "mapped").id());
            assertEquals(
                    new LineageQueryServiceImpl(store)
                            .graph(
                                    "table:S.IN",
                                    "both",
                                    new LineageTraversalDO(2, 20, true, 20),
                                    "",
                                    "mapped"),
                    queries.graph(
                            "table:S.IN",
                            "both",
                            new LineageTraversalDO(2, 20, true, 20),
                            "",
                            "mapped"));
        }
        verify(transport).applyChanges(org.mockito.ArgumentMatchers.anyList(), any(), any(), any(), any(), any(), any());
        verify(transport).publishCatalog(any(), anyString(), any(), any(), any());
    }

    /** Compare the HTTP representation, including numeric JSON types, with the legacy assertions. */
    private static java.util.Map<String, Object> wire(Object value) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            return mapper.readValue(
                    mapper.writeValueAsBytes(value),
                    new com.fasterxml.jackson.core.type.TypeReference<
                            java.util.Map<String, Object>>() {});
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }
}
