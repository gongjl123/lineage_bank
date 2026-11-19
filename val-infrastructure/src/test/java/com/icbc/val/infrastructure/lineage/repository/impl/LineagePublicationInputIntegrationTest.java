package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.LineageDocumentChangesDO;
import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.*;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.infrastructure.lineage.local.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.*;
import static org.junit.Assert.*;

public class LineagePublicationInputIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private DataSource source;
    private LineageRepositoryImpl repository;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final List<String> queries = new ArrayList<>();
    private List<LineageStoredDocumentDO> documents;
    private LineageGraph graph;

    @Before
    public void setup() throws Exception {
        var data = new SQLiteDataSource();
        data.setUrl("jdbc:sqlite:" + temporary.newFile());
        source =
                new DelegatingDataSource(data) {
                    @Override
                    public Connection getConnection() throws SQLException {
                        var connection = super.getConnection();
                        return (Connection)
                                Proxy.newProxyInstance(
                                        Connection.class.getClassLoader(),
                                        new Class<?>[] {Connection.class},
                                        (proxy, method, args) -> {
                                            if ("prepareStatement".equals(method.getName())) {
                                                queries.add(String.valueOf(args[0]));
                                            }
                                            try {
                                                return method.invoke(connection, args);
                                            } catch (InvocationTargetException failure) {
                                                throw failure.getCause();
                                            }
                                        });
                    }
                };
        repository = LineageLocalStorage.open(source, "sqlite", "");
        var a =
                new LineageDocumentDO(
                        "1.0",
                        "a",
                        "a.sql",
                        List.of(
                                new Derivation(
                                        "S.A::X",
                                        List.of(
                                                LineageSource.column("S.IN::X", "p"),
                                                LineageSource.constant("1", "p")),
                                        Map.of(),
                                        Map.of())),
                        Map.of());
        var b =
                new LineageDocumentDO(
                        "1.0",
                        "b",
                        "b.sql",
                        List.of(new Derivation("S.B::X", List.of(), Map.of(), Map.of())),
                        Map.of());
        documents =
                List.of(
                        new LineageStoredDocumentDO(
                                "a",
                                "east",
                                "a.json",
                                "hash",
                                json.readTree("{}"),
                                a,
                                List.of(),
                                Instant.now()),
                        new LineageStoredDocumentDO(
                                "b",
                                "east",
                                "b.json",
                                "hash",
                                json.readTree("{}"),
                                b,
                                List.of(),
                                Instant.now()));
        graph = new LineageGraph(List.of(a, b), List.of());
        repository.replaceAll(documents, graph);
        queries.clear();
    }

    @After
    public void close() {
        repository.close();
    }

    @Test
    public void testStreamingInputAdmitsBeforeVisitingAndPreparationKeepsItsOwnBudget()
            throws Exception {
        var version = repository.revision();
        var seen = new ArrayList<LineageStoredDocumentDO>();
        var input =
                repository.visitForPublication(
                        version, LineagePublicationLimitsDO.defaults(), seen::add);
        assertTrue(input.state().documents().isEmpty());
        assertEquals(2, input.documentSizes().size());
        assertEquals(List.of("a", "b"), seen.stream().map(LineageStoredDocumentDO::id).toList());
        assertEquals(documents.get(0).normalized(), seen.get(0).normalized());
        var visited = new AtomicInteger();
        assertThrows(
                LineagePublicationLimitException.class,
                () ->
                        repository.visitForPublication(
                                version,
                                new LineagePublicationLimitsDO(10, 1, 100, 100, 30),
                                row -> visited.incrementAndGet()));
        assertEquals(0, visited.get());
        assertThrows(
                LineageReadVersionException.class,
                () ->
                        repository.visitForPublication(
                                new DatabaseRevision(
                                        version.epoch(),
                                        version.revision() + 1,
                                        version.documentRevision(),
                                        version.catalogVersion(),
                                        "stale"),
                                LineagePublicationLimitsDO.defaults(),
                                seen::add));
        var reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(1, 10000, 30));
        {
            assertEquals(
                    24,
                    (int)
                            reads.readForPreparation(
                                    version,
                                    LineagePublicationLimitsDO.defaults(),
                                    s -> {
                                        var holder =
                                                (org.springframework.jdbc.datasource
                                                                .ConnectionHolder)
                                                        org.springframework.transaction.support
                                                                .TransactionSynchronizationManager
                                                                .getResource(source);
                                        assertNotNull(holder);
                                        assertTrue(holder.getTimeToLiveInSeconds() > 30);
                                        int count = 0;
                                        for (int i = 0; i < 12; i++) {
                                            count += s.storedDocuments(List.of("a", "b")).size();
                                        }
                                        return count;
                                    }));
        }
        assertTrue(
                reads.read(
                        version,
                        s -> {
                            var holder =
                                    (org.springframework.jdbc.datasource.ConnectionHolder)
                                            org.springframework.transaction.support
                                                    .TransactionSynchronizationManager.getResource(
                                                    source);
                            assertNotNull(holder);
                            assertTrue(holder.getTimeToLiveInSeconds() <= 30);
                            return true;
                        }));
        assertThrows(
                LineageReadLimitException.class,
                () -> reads.read(version, s -> s.storedDocuments(List.of("a", "b"))));
    }

    @Test
    public void testAdmittedSizesAndDocumentsShareOneVersion() {
        var limits =
                new com.icbc.val.infrastructure.config.LineageStorageConfig()
                        .lineagePublicationLimits(5000, 536870912, 500000, 2000000, 300);
        var input = repository.loadForPublication(repository.revision(), limits);
        assertEquals(repository.revision(), input.state().revision());
        assertEquals(2, input.state().documents().size());
        var total = new LineagePublicationSizeDO(0, 0, 0, 0);
        for (var value : input.documentSizes().values()) {
            total = total.plus(value);
        }
        assertEquals(2, total.documents());
        assertEquals(2, total.derivations());
        assertEquals(2, total.relations());
        assertTrue(total.payloadBytes() > 0);
        assertEquals(documents.get(0).normalized(), input.state().documents().get(0).normalized());
        var revision = repository.revision();
        assertThrows(
                LineageReadVersionException.class,
                () ->
                        repository.loadForPublication(
                                new DatabaseRevision(
                                        revision.epoch(),
                                        revision.revision() + 1,
                                        revision.documentRevision(),
                                        revision.catalogVersion(),
                                        "wrong"),
                                limits));
    }

    @Test
    public void testOversizedAndCorruptOriginalsAreRejectedBeforePayloadFetch() throws Exception {
        var revision = repository.revision();
        for (var limits :
                List.of(
                        new LineagePublicationLimitsDO(1, 100000, 100, 100, 30),
                        new LineagePublicationLimitsDO(10, 1, 100, 100, 30),
                        new LineagePublicationLimitsDO(10, 100000, 1, 100, 30),
                        new LineagePublicationLimitsDO(10, 100000, 100, 1, 30))) {
            assertThrows(
                    LineagePublicationLimitException.class,
                    () -> repository.loadForPublication(revision, limits));
        }
        assertFalse(
                queries.stream()
                        .anyMatch(
                                q ->
                                        q.contains("SELECT data FROM")
                                                || q.contains(
                                                        "SELECT id,line,filename,hash,original_key")));
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            s.executeUpdate(
                    "UPDATE payloads SET data=CAST('broken'||printf('%100000s',' ') AS BLOB) WHERE key LIKE 'original:a:%'");
        }
        assertThrows(
                LineagePublicationLimitException.class,
                () ->
                        repository.loadForPublication(
                                revision, new LineagePublicationLimitsDO(10, 1000, 100, 100, 30)));
        assertThrows(
                LineageStorageException.class,
                () ->
                        repository.loadForPublication(
                                revision, LineagePublicationLimitsDO.defaults()));
    }

    @Test
    public void testCheckpointDuringProjectionRollsBackDataMarkerAndOperation() throws Exception {
        try (var c = source.getConnection();
                var s = c.createStatement()) {
            for (String name :
                    List.of(
                            "映射查询投影V1.sql",
                            "查询投影V1升级V2.sql",
                            "查询投影V2升级V3.sql",
                            "查询投影V3升级V4.sql",
                            "查询投影V4升级V5.sql")) {
                for (String sql :
                        Files.readString(Path.of("..", "deploy", name))
                                .replace("lineage_", "")
                                .split(";")) {
                    if (!sql.isBlank()) {
                        s.execute(sql);
                    }
                }
            }
        }
        var lease = repository.acquireWrite("initial", 120000);
        try {
            repository.publishQueryProjection(
                    new MappedLineageGraph(graph, TableNameMapper.empty(), NameDictionary.empty()),
                    lease,
                    repository.revision());
        } finally {
            repository.releaseWrite(lease);
        }
        var before = repository.revision();
        var altered =
                documents
                        .get(0)
                        .relocated(
                                "a",
                                "east",
                                documents.get(0).normalized(),
                                List.of(),
                                Instant.now());
        var next =
                new LineageGraph(
                        List.of(altered.normalized(), documents.get(1).normalized()), List.of());
        var stop = repository.acquireWrite("stopped", 120000);
        var calls = new AtomicInteger();
        try {
            assertThrows(
                    LineagePublicationLimitException.class,
                    () ->
                            repository.applyChanges(
                                    new LineageDocumentChangesDO(List.of(altered), List.of()),
                                    next,
                                    ignored -> {},
                                    stop,
                                    before,
                                    new MappedLineageGraph(
                                            next, TableNameMapper.empty(), NameDictionary.empty()),
                                    () -> {
                                        if (calls.incrementAndGet() > 4) {
                                            throw new LineagePublicationLimitException("stop");
                                        }
                                    }));
        } finally {
            repository.releaseWrite(stop);
        }
        assertEquals(before, repository.revision());
        assertNull(repository.committedRevision("stopped"));
        var reads =
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(1000, 1024 * 1024, 30));
        assertEquals(
                "table:S.A",
                reads.read(before, s -> s.mapped().nodes(List.of("table:S.A")).get(0).id()));
    }
}
