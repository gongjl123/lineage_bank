package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class CatalogMaintenanceIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testPublishesWithoutReparsingDocumentsAndRestoresNamesAfterRestart()
            throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        LineageRepositoryImpl repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "");
        LineageServiceImpl store = store(repository);
        wire(store.importFiles(List.of(file("first")), false));
        LineageSnapshot initial = store.snapshot();
        Map<String, Object> names =
                Map.of(
                        "format_version",
                        1,
                        "names",
                        List.of(
                                Map.of(
                                        "source_type",
                                        "east",
                                        "table_name_en",
                                        "ACCOUNT",
                                        "table_name_cn",
                                        "账户",
                                        "field_name_en",
                                        "ID",
                                        "field_name_cn",
                                        "账户编号")));
        String token = String.valueOf(wire(store.previewCatalog(names)).get("previewToken"));
        assertNotNull(wire(store.catalogs()).get("content"));
        assertThrows(
                IllegalStateException.class, () -> wire(store.publishCatalog(names, "invalid")));
        assertEquals(
                1L, ((Number) wire(store.publishCatalog(names, token)).get("version")).longValue());
        assertSame(initial.raw(), store.snapshot().raw());
        assertSame(initial.mapped().projectedGraph(), store.snapshot().mapped().projectedGraph());
        assertEquals(
                "账户编号",
                store.snapshot().mapped().node("column:S.BD_ODS_ACCOUNT::ID").get("chinese_name"));
        assertFalse((Boolean) wire(store.publishCatalog(
                                names,
                                String.valueOf(
                                        wire(store.previewCatalog(names)).get("previewToken"))))
                        .get("changed"));
        assertEquals(1, catalogCount(source));
        Map<String, Object> mappings =
                Map.of(
                        "format_version",
                        1,
                        "mappings",
                        List.of(Map.of("source", "S.BD_ODS_ACCOUNT", "target", "BUS.ACCOUNT")));
        String mappingToken =
                String.valueOf(wire(store.previewCatalog(mappings)).get("previewToken"));
        wire(store.importFiles(List.of(file("second")), false));
        assertThrows(
                IllegalStateException.class,
                () -> wire(store.publishCatalog(mappings, mappingToken)));
        String freshToken =
                String.valueOf(wire(store.previewCatalog(mappings)).get("previewToken"));
        LineageSnapshot beforeFailure = store.snapshot();
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute(
                    "CREATE TRIGGER fail_mapping BEFORE INSERT ON fsis_table_mappings BEGIN SELECT RAISE(ABORT,'test failure'); END");
        }
        assertThrows(
                LineageStorageException.class,
                () -> wire(store.publishCatalog(mappings, freshToken)));
        assertSame(beforeFailure, store.snapshot());
        try (var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("DROP TRIGGER fail_mapping");
        }
        assertEquals(
                2L,
                ((Number) wire(store.publishCatalog(mappings, freshToken)).get("version"))
                        .longValue());
        assertSame(beforeFailure.raw(), store.snapshot().raw());
        assertNotSame(
                beforeFailure.mapped().projectedGraph(),
                store.snapshot().mapped().projectedGraph());
        assertEquals(2, store.snapshot().documents().size());
        assertEquals("BUS.ACCOUNT", store.tableNameMapper().mappedTable("S.BD_ODS_ACCOUNT"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        wire(
                                store.publishCatalog(
                                        Map.of("format_version", 1, "note", "x".repeat(1001)),
                                        "invalid")));
        LineageServiceImpl reopened =
                store(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", ""));
        assertEquals(2L, ((Number) wire(reopened.catalogs()).get("version")).longValue());
        assertEquals(1, reopened.snapshot().catalog().dictionary().entries().size());
        assertEquals("BUS.ACCOUNT", reopened.tableNameMapper().mappedTable("S.BD_ODS_ACCOUNT"));
        assertEquals(2, reopened.snapshot().documents().size());
        assertEquals(
                "账户编号",
                reopened.snapshot()
                        .mapped()
                        .node("column:S.BD_ODS_ACCOUNT::ID")
                        .get("chinese_name"));
    }

    private int catalogCount(SQLiteDataSource source) throws Exception {
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT count(*) FROM catalog_releases")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private LineageServiceImpl store(LineageRepositoryImpl repository) {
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

    private ImportFile file(String id) {
        return new ImportFile(
                BusinessLine.STANDARD,
                id + ".json",
                """
                {"schema_version":"1.0","dataset_id":"%s","script_name":"sample.sql","derivations":[{
                 "target":"S.BD_ODS_ACCOUNT::ID","sources":[{"kind":"column","ref":"S.INPUT::ID","path":"p"}],
                 "transform_logic":{"p":{"expression":"A.ID"}}}]}
                """
                        .formatted(id));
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
