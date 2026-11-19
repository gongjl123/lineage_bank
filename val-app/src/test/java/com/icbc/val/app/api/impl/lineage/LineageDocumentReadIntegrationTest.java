package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.exception.LineageReadVersionException;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.validator.*;
import java.time.Instant;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.Assert.*;

public class LineageDocumentReadIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private LineageServiceImpl store;
    private SQLiteDataSource source;

    @Before
    public void setup() throws Exception {
        source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile());
        var repository = LineageLocalStorage.open(source, "sqlite", "");
        var documents = new ArrayList<LineageStoredDocumentDO>();
        for (int i = 0; i < 4; i++) {
            var metadata = new LinkedHashMap<String, Object>();
            metadata.put("business_line", "east");
            if (i == 2) {
                metadata.put("application", "APP");
                metadata.put("import_schema", "S");
            }
            if (i == 3) {
                metadata.put("application", null);
            }
            var normalized =
                    new LineageDocumentDO(
                            "1.0",
                            "east:d" + i,
                            i == 1 ? "Needle_%!'中文.sql" : "script" + i + ".sql",
                            List.of(
                                    new Derivation(
                                            "S.T" + i + "::X", List.of(), Map.of(), Map.of())),
                            metadata);
            var issues =
                    List.of(
                            LineageIssue.of(
                                    "SAMPLE",
                                    "中文提示",
                                    "east:d" + i,
                                    "p",
                                    LineageIssue.Severity.WARNING));
            documents.add(
                    new LineageStoredDocumentDO(
                            normalized.datasetId(),
                            i == 1 ? "cbirc" : "east",
                            i == 2 ? "File_%!'中文.json" : "file" + i + ".json",
                            "hash" + i,
                            json.readTree("{\"original\":" + i + "}"),
                            normalized,
                            issues,
                            Instant.parse("2026-11-03T01:00:00Z")));
        }
        repository.replaceAll(
                documents,
                new LineageGraph(
                        documents.stream().map(LineageStoredDocumentDO::normalized).toList(),
                        List.of()));
        store =
                new LineageServiceImpl(
                        repository,
                        new LineageDocumentConverter(
                                new LineageJsonParser(),
                                new LineageSchemaValidator(),
                                new LineageSemanticValidator()),
                        relation -> true,
                        TableNameMapper.empty(),
                        NameDictionary.empty());
    }

    @After
    public void close() {
        store.close();
    }

    private void set(String name, Object value) throws Exception {
        var field = LineageServiceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(store, value);
    }

    private void enable() throws Exception {
        set(
                "readRepository",
                new LineageReadRepositoryImpl(
                        source,
                        LineageLocalMyBatis.sessions(source),
                        new DataSourceTransactionManager(source),
                        "sqlite",
                        "",
                        "",
                        new LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30)));
        set("detailReadEnabled", true);
        var current = store.snapshot();
        set(
                "snapshot",
                new LineageSnapshot(
                        null,
                        null,
                        Map.of(),
                        current.catalog(),
                        current.catalogVersion(),
                        current.revision()));
    }

    @Test
    public void testListsAndBothDetailsMatchWithoutResidentDocumentsOrOptionalProjection()
            throws Exception {
        var expected = new ArrayList<Object>();
        var parameters = new ArrayList<List<Object>>();
        for (String line : List.of("", "east", "CBIRC", "unknown")) {
            for (String app : List.of("", "app", "APP", "other")) {
                for (String q : List.of("", "needle", "FILE", "中文", "_%!", "' OR 1=1 --")) {
                    for (int offset : List.of(0, 1, 100)) {
                        parameters.add(List.of(line, app, q, offset));
                        expected.add(json.valueToTree(store.documents(line, app, q, offset, 1)));
                    }
                }
            }
        }
        var details = new LinkedHashMap<String, List<Object>>();
        for (String id : store.snapshot().documents().keySet()) {
            details.put(
                    id,
                    List.of(
                            json.valueToTree(store.document(id, true)),
                            json.valueToTree(store.document(id, false))));
        }
        var metadata = json.valueToTree(store.metadata());
        enable();
        for (int i = 0; i < parameters.size(); i++) {
            var p = parameters.get(i);
            assertEquals(
                    p.toString(),
                    expected.get(i),
                    json.valueToTree(
                            store.documents(
                                    (String) p.get(0),
                                    (String) p.get(1),
                                    (String) p.get(2),
                                    (int) p.get(3),
                                    1)));
        }
        for (var entry : details.entrySet()) {
            assertEquals(
                    entry.getValue().get(0),
                    json.valueToTree(store.document(entry.getKey(), true)));
            assertEquals(
                    entry.getValue().get(1),
                    json.valueToTree(store.document(entry.getKey(), false)));
        }
        assertEquals(metadata, json.valueToTree(store.metadata()));
        assertThrows(IllegalArgumentException.class, () -> store.document("missing", true));
    }

    @Test
    public void testMissingRepositoryAndChangedVersionFailExplicitly() throws Exception {
        set("detailReadEnabled", true);
        assertThrows(IllegalStateException.class, () -> store.documents("", "", "", 0, 1));
        enable();
        var current = store.snapshot();
        var version = current.revision();
        set(
                "snapshot",
                current.withRevision(
                        new DatabaseRevision(
                                version.epoch(),
                                version.revision() + 1,
                                version.documentRevision(),
                                version.catalogVersion(),
                                "changed")));
        assertThrows(LineageReadVersionException.class, () -> store.document("east:d0", true));
        assertThrows(LineageReadVersionException.class, () -> store.documents("", "", "", 0, 1));
    }
}
