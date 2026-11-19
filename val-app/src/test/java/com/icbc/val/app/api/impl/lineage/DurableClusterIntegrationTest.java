package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;

import com.icbc.val.api.lineage.LineageUploadException;
import com.icbc.val.api.lineage.param.LineageUploadFileParam;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.Assert.*;

public class DurableClusterIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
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

    private ImportFile file(String id, String script) {
        return new ImportFile(
                BusinessLine.YBT,
                id + ".json",
                """
                {"schema_version":"1.0","dataset_id":"%s","script_name":"%s","metadata":{"text":"é账户😀"},
                 "derivations":[{"target":"S.OUT::ID","sources":[{"kind":"column","ref":"S.INPUT::ID","path":"p"}],
                    "transform_logic":{"p":{"expression":"S.INPUT.ID"}}}]}
                """
                        .formatted(id, script));
    }

    private Map<String, Object> await(LineageImportJobServiceImpl jobs, String id)
            throws Exception {
        return awaitStatus(jobs, id, "succeeded");
    }

    private Map<String, Object> awaitStatus(
            LineageImportJobServiceImpl jobs, String id, String expectedStatus) throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            if (attempt % 5 == 0) {
                jobs.recoverPending();
            }
            Map<String, Object> result = wire(jobs.get(id));
            if (List.of("succeeded", "failed").contains(result.get("status"))) {
                assertEquals(String.valueOf(result), expectedStatus, result.get("status"));
                return result;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Durable job did not finish: " + wire(jobs.get(id)));
    }

    @Test
    public void testUploadsJobsAndResultsSurviveRoutingAndRecreatingAnInstance() throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        Path root = temporary.newFolder("shared").toPath();
        try (LineageServiceImpl a = store(repository);
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                LineageImportJobServiceImpl jobsA = new LineageImportJobServiceImpl(a);
                LineageImportJobServiceImpl jobsB = new LineageImportJobServiceImpl(b);
                LineageUploadServiceImpl uploadsA =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobsA);
                LineageUploadServiceImpl uploadsB =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobsB)) {
            byte[] first = file("one", "one.sql").content().getBytes(StandardCharsets.UTF_8);
            byte[] second = file("two", "two.sql").content().getBytes(StandardCharsets.UTF_8);
            String session =
                    String.valueOf(
                            wire(uploadsA.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "dir/one.json", first.length, 0),
                                                    new LineageUploadFileParam(
                                                            "dir/two.json", second.length, 0)),
                                            BusinessLine.YBT))
                                    .get("id"));
            wire(uploadsB.upload(session, 0, new ByteArrayInputStream(first), first.length));
            assertEquals(1L, ((Number) wire(uploadsA.get(session)).get("uploaded")).longValue());
            uploadsA.close();
            try (LineageUploadServiceImpl recreated =
                    new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobsA)) {
                assertEquals(
                        1L, ((Number) wire(recreated.get(session)).get("uploaded")).longValue());
                wire(recreated.upload(session, 1, new ByteArrayInputStream(second), second.length));
                String preview =
                        String.valueOf(wire(uploadsB.submit(session, true, jobsB)).get("id"));
                await(jobsA, preview);
                assertEquals("validated", wire(recreated.get(session)).get("status"));
                String commit =
                        String.valueOf(wire(recreated.submit(session, false, jobsA)).get("id"));
                Map<String, Object> complete = await(jobsB, commit);
                assertTrue(complete.containsKey("result"));
                assertEquals("succeeded", wire(uploadsB.get(session)).get("status"));
                assertEquals(commit, wire(uploadsB.submit(session, false, jobsB)).get("id"));
                b.refreshIfChanged();
                assertEquals(2, b.snapshot().documents().size());
                assertEquals(a.snapshot().revision(), b.snapshot().revision());
                assertTrue(repository.sharedRecords("uploads", true, 10).isEmpty());
                String cancelled =
                        String.valueOf(
                                wire(recreated.create(
                                                List.of(
                                                        new LineageUploadFileParam(
                                                                "cancel.json", first.length, 0)),
                                                BusinessLine.YBT))
                                        .get("id"));
                assertEquals("cancelled", wire(uploadsB.cancel(cancelled)).get("status"));
                recreated.scheduledCleanup();
                List<String> sessions = new ArrayList<>();
                for (int index = 0; index < 4; index++) {
                    sessions.add(
                            String.valueOf(
                                    wire(uploadsB.create(
                                                    List.of(
                                                            new LineageUploadFileParam(
                                                                    "quota.json", first.length, 0)),
                                                    BusinessLine.YBT))
                                            .get("id")));
                }
                assertThrows(
                        LineageUploadException.class,
                        () ->
                                wire(
                                        recreated.create(
                                                List.of(
                                                        new LineageUploadFileParam(
                                                                "more.json", first.length, 0)),
                                                BusinessLine.YBT)));
                for (String id : sessions) {
                    wire(recreated.cancel(id));
                }
            }
            assertEquals(1, count(source, "operation_publications"));
        }
    }

    @Test
    public void testRecoveryOfAnUnchangedTaskNeverOverwritesANewerSynchronousUpdate()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        Path root = temporary.newFolder("inputs").toPath();
        try (LineageServiceImpl a = store(repository);
                LineageServiceImpl b =
                        store(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                        source, "sqlite", ""));
                LineageImportJobServiceImpl jobsA = new LineageImportJobServiceImpl(a);
                LineageImportJobServiceImpl jobsB = new LineageImportJobServiceImpl(b)) {
            ImportFile original = file("one", "old.sql");
            a.importFiles(List.of(original), false);
            String id = jobsA.submit(List.of(original), false);
            Map<String, Object> first = await(jobsA, id);
            assertEquals(0, ((Map<?, ?>) first.get("result")).get("changed"));
            assertNotNull(repository.committedRevision(id));
            LineageSharedRecordDO terminal = repository.sharedRecord("jobs", id);
            Map<String, Object> crashed = new LinkedHashMap<>(terminal.data());
            crashed.remove("result");
            crashed.remove("finished_at");
            crashed.put("status", "running");
            crashed.put("worker_token", "dead-process");
            forceActive(source, id, crashed);
            b.importFiles(List.of(file("one", "new.sql")), false);
            DatabaseRevision newer = b.snapshot().revision();
            int publicationsBeforeRecovery = count(source, "operation_publications");
            jobsB.recoverPending();
            Map<String, Object> recovered = await(jobsB, id);
            assertTrue((Boolean) ((Map<?, ?>) recovered.get("result")).get("recovered"));
            assertEquals(newer, repository.revision());
            assertEquals("new.sql", repository.loadDocuments().get(0).normalized().scriptName());
            assertEquals(publicationsBeforeRecovery, count(source, "operation_publications"));
        }
    }

    @Test
    public void testExpiredUploadCannotOverwriteTheReplacementOrReleaseItsReservation()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        Path root = temporary.newFolder("upload-fence").toPath();
        try (LineageServiceImpl store = store(repository);
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
                LineageUploadServiceImpl a =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs);
                LineageUploadServiceImpl b =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs)) {
            byte[] bytes = file("fenced", "one.sql").content().getBytes(StandardCharsets.UTF_8);
            String id =
                    String.valueOf(
                            wire(a.create(
                                            List.of(
                                                    new LineageUploadFileParam(
                                                            "fenced.json", bytes.length, 0)),
                                            BusinessLine.YBT))
                                    .get("id"));
            java.io.InputStream delayed =
                    new ByteArrayInputStream(bytes) {
                        boolean replaced;

                        @Override
                        public synchronized int read(byte[] buffer, int offset, int length) {
                            if (!replaced) {
                                replaced = true;
                                try (Connection connection = source.getConnection();
                                        PreparedStatement statement =
                                                connection.prepareStatement(
                                                        "UPDATE shared_records SET updated_at=0 WHERE kind='uploads' AND id=?")) {
                                    statement.setString(1, id);
                                    statement.executeUpdate();
                                    wire(
                                            b.upload(
                                                    id,
                                                    0,
                                                    new ByteArrayInputStream(bytes),
                                                    bytes.length));
                                } catch (Exception exception) {
                                    throw new AssertionError(exception);
                                }
                            }
                            return super.read(buffer, offset, length);
                        }
                    };
            assertThrows(
                    LineageUploadException.class,
                    () -> wire(a.upload(id, 0, delayed, bytes.length)));
            assertEquals(1L, ((Number) wire(b.get(id)).get("uploaded")).longValue());
            assertTrue(
                    Boolean.TRUE.equals(
                            repository.sharedRecord("uploads", id).data().get("reserved")));
            String task = String.valueOf(wire(b.submit(id, false, jobs)).get("id"));
            await(jobs, task);
            assertEquals(1, store.snapshot().documents().size());
        }
    }

    @Test
    public void testAnExpiredRecordFromAnotherInstanceDoesNotFailAnUnrelatedRequest()
            throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        LineageRepository delayed =
                org.mockito.Mockito.mock(
                        LineageRepository.class,
                        org.mockito.AdditionalAnswers.delegatesTo(repository));
        Path root = temporary.newFolder("expiry-race").toPath();
        try (LineageServiceImpl store = store(repository);
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store);
                LineageUploadServiceImpl a =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, delayed, jobs);
                LineageUploadServiceImpl b =
                        new LineageUploadServiceImpl(1, 2, 3, 3600, repository, jobs)) {
            var declaration = List.of(new LineageUploadFileParam("one.json", 10, 0));
            String id = String.valueOf(wire(b.create(declaration, BusinessLine.YBT)).get("id"));
            java.util.concurrent.atomic.AtomicBoolean first =
                    new java.util.concurrent.atomic.AtomicBoolean(true);
            org.mockito.Mockito.doAnswer(
                            invocation -> {
                                List<LineageSharedRecordDO> scanned =
                                        repository.sharedRecords("uploads", true, 100);
                                if (first.getAndSet(false)) {
                                    try (Connection connection = source.getConnection();
                                            PreparedStatement statement =
                                                    connection.prepareStatement(
                                                            "UPDATE shared_records SET expires_at=1 WHERE kind='uploads' AND id=?")) {
                                        statement.setString(1, id);
                                        statement.executeUpdate();
                                    }
                                    assertThrows(
                                            LineageUploadException.class, () -> wire(b.get(id)));
                                }
                                return scanned;
                            })
                    .when(delayed)
                    .sharedRecords("uploads", true, 100);
            String other = String.valueOf(wire(a.create(declaration, BusinessLine.YBT)).get("id"));
            assertEquals("uploading", wire(a.get(other)).get("status"));
            wire(a.cancel(other));
        }
    }

    @Test
    public void testRecoversQueuedInputsAndRejectsADifferentStorageMount() throws Exception {
        SQLiteDataSource source = source();
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        Path root = temporary.newFolder("persistent").toPath();
        try (LineageServiceImpl store = store(repository);
                LineageImportJobServiceImpl jobs = new LineageImportJobServiceImpl(store)) {
            SharedFiles shared = new SharedFiles(repository);
            String id = UUID.randomUUID().toString().replace("-", "");
            repository.createSharedRecord(
                    "jobs",
                    id,
                    job(id, "queued"),
                    true,
                    0,
                    new LineageSharedRecordLimitsDO(0, 1, 0));
            List<Map<String, Object>> manifest =
                    shared.stage(List.of(file("recovered", "recover.sql")), id, 1000000);
            repository.createSharedRecord(
                    "job-inputs",
                    id,
                    Map.of("files", manifest),
                    false,
                    0,
                    new LineageSharedRecordLimitsDO(0, 0, 0));
            jobs.recoverPending();
            assertEquals("succeeded", await(jobs, id).get("status"));
            assertEquals(1, store.snapshot().documents().size());
            Path other = temporary.newFolder("wrong-mount").toPath();
            assertNotNull(new SharedFiles(repository));
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            shared.restore(
                                    List.of(Map.of("path", "../escape.json", "external", false))));
            String abandoned = UUID.randomUUID().toString().replace("-", "");
            Map<String, Object> preparing = job(abandoned, "preparing");
            repository.createSharedRecord(
                    "jobs",
                    abandoned,
                    preparing,
                    true,
                    0,
                    new LineageSharedRecordLimitsDO(0, 1, 0));
            try (Connection connection = source.getConnection();
                    PreparedStatement sql =
                            connection.prepareStatement(
                                    "UPDATE shared_records SET updated_at=0 WHERE kind='jobs' AND id=?")) {
                sql.setString(1, abandoned);
                sql.executeUpdate();
            }
            var failed = awaitStatus(jobs, abandoned, "failed");
            assertEquals("failed", failed.get("phase"));
        }
    }

    private Map<String, Object> job(String id, String status) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.putAll(
                Map.of(
                        "id",
                        id,
                        "status",
                        status,
                        "phase",
                        "queued",
                        "total",
                        1,
                        "operation",
                        "import",
                        "dry_run",
                        false,
                        "worker_token",
                        "",
                        "started_at",
                        System.currentTimeMillis(),
                        "updated_at",
                        System.currentTimeMillis()));
        return data;
    }

    private void forceActive(SQLiteDataSource source, String id, Map<String, Object> data)
            throws Exception {
        try (Connection connection = source.getConnection();
                PreparedStatement sql =
                        connection.prepareStatement(
                                "UPDATE shared_records SET payload=?,active=1,updated_at=0,version=version+1 WHERE kind='jobs' AND id=?")) {
            sql.setString(1, new ObjectMapper().writeValueAsString(data));
            sql.setString(2, id);
            sql.executeUpdate();
        }
    }

    private int count(SQLiteDataSource source, String table) throws Exception {
        try (Connection connection = source.getConnection();
                Statement sql = connection.createStatement();
                ResultSet rows = sql.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next();
            return rows.getInt(1);
        }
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
