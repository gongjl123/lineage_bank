package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.config.LineageStorageConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class CatalogPersistenceIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testRestoresCurrentNamesAndKeepsOnlyThePublishedCatalog() throws Exception {
        SQLiteDataSource source = source();
        try (var repository =
                com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                        source, "sqlite", "")) {
            var mapper =
                    repository.loadTableNameMapper(
                            () ->
                                    new TableNameMapper(
                                            Map.of("S.A", "BUS.A"),
                                            Map.of("S.A", List.of("fixture")),
                                            "fixture",
                                            "hash",
                                            "seed",
                                            null));
            var seed =
                    new ObjectMapper()
                            .readTree(getClass().getResourceAsStream("/catalog-test-names.json"));
            NameDictionary names =
                    new NameDictionary(
                            new ObjectMapper()
                                    .convertValue(
                                            seed.get("entries"),
                                            new com.fasterxml.jackson.core.type.TypeReference<
                                                    List<Map<String, Object>>>() {}),
                            new ObjectMapper()
                                    .convertValue(
                                            seed.get("sources"),
                                            new com.fasterxml.jackson.core.type.TypeReference<
                                                    List<Map<String, Object>>>() {}),
                            "seed",
                            null);
            CatalogBundle baseline = new CatalogBundle(mapper, names);
            assertEquals(1, repository.initializeCatalog(baseline));
            assertEquals(1, repository.initializeCatalog(baseline));
            assertEquals(
                    baseline.fingerprint(), repository.loadState(false).catalog().fingerprint());
            assertEquals(
                    "fixture",
                    repository.loadState(false).catalog().mapper().summary().get("workbook"));
            assertNotNull(
                    repository.loadState(false).catalog().mapper().summary().get("initialized_at"));
            var configuration = new LineageStorageConfig();
            assertTrue(configuration.tableNameMapperSeed().mappings().isEmpty());
            assertEquals(1, configuration.nameDictionarySeed(repository).entries().size());
            var empty = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
            assertEquals(2, repository.publishCatalog(1, empty, "Explicitly empty"));
            assertEquals(1, catalogCount(source));
            try (var reopened =
                    com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                            source, "sqlite", "")) {
                assertTrue(
                        reopened.loadTableNameMapper(
                                        () -> {
                                            throw new AssertionError("Do not reseed");
                                        })
                                .mappings()
                                .isEmpty());
                assertTrue(
                        reopened.loadNameDictionary(
                                        () -> {
                                            throw new AssertionError("Do not reseed");
                                        })
                                .entries()
                                .isEmpty());
                assertEquals(3, reopened.publishCatalog(2, baseline, "New publication"));
                assertEquals(1, catalogCount(source));
                assertThrows(
                        IllegalStateException.class,
                        () -> reopened.publishCatalog(1, empty, "Stale"));
                assertEquals(
                        "BUS.A",
                        reopened.loadTableNameMapper(TableNameMapper::empty).mappedTable("S.A"));
            }
        }
    }

    @Test
    public void testRejectsMissingCurrentCatalogData() throws Exception {
        SQLiteDataSource source = source();
        try (var repository =
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", "");
                var connection = source.getConnection();
                var sql = connection.createStatement()) {
            var baseline =
                    new CatalogBundle(
                            new TableNameMapper(
                                    Map.of("S.A", "S.B"), Map.of(), "test", "", "seed", null),
                            NameDictionary.empty());
            assertEquals(1, repository.initializeCatalog(baseline));
            assertTrue(repository.loadNameDictionary(NameDictionary::empty).entries().isEmpty());
            sql.executeUpdate("DELETE FROM catalog_releases");
            assertThrows(
                    LineageStorageException.class,
                    () -> repository.loadTableNameMapper(TableNameMapper::empty));
            assertThrows(IllegalArgumentException.class, () -> repository.loadState(false));
        }
    }

    @Test
    public void testFailedPublicationPreservesCurrentCatalogAndSuccessfulPublicationRemovesOldRows()
            throws Exception {
        SQLiteDataSource source = source();
        try (var repository =
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", "");
                var connection = source.getConnection();
                var sql = connection.createStatement()) {
            var empty = new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty());
            assertEquals(0, repository.initializeCatalog(empty));
            var next =
                    empty.merge(
                            Map.of(
                                    "format_version",
                                    1,
                                    "mappings",
                                    List.of(Map.of("source", "S.A", "target", "S.B"))));
            assertEquals(1, repository.publishCatalog(0, next, "First"));
            sql.executeUpdate(
                    "INSERT INTO catalog_releases(version,payload,summary,note,created_at,mapping_initialized_at) SELECT 0,payload,summary,'old',created_at,mapping_initialized_at FROM catalog_releases WHERE version=1");
            var before = repository.revision();
            sql.execute(
                    "CREATE TRIGGER fail_release BEFORE DELETE ON catalog_releases WHEN OLD.version=0 BEGIN SELECT RAISE(ABORT,'test failure'); END");
            var changed =
                    next.merge(
                            Map.of(
                                    "format_version",
                                    1,
                                    "mappings",
                                    List.of(Map.of("source", "S.A", "target", "S.NEW"))));
            assertThrows(
                    LineageStorageException.class,
                    () -> repository.publishCatalog(1, changed, "Fail"));
            assertEquals(before, repository.revision());
            assertEquals(2, catalogCount(source));
            assertEquals("S.B", repository.loadState(false).catalog().mapper().mappedTable("S.A"));
            sql.execute("DROP TRIGGER fail_release");
            assertEquals(2, repository.publishCatalog(1, changed, "Success"));
            assertEquals(1, catalogCount(source));
            assertEquals(
                    changed.fingerprint(), repository.loadState(false).catalog().fingerprint());
        }
    }

    @Test
    public void testLoadsInitialMappingRowsWithoutCreatingACatalogRelease() throws Exception {
        SQLiteDataSource source = source();
        try (var repository =
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", "");
                var connection = source.getConnection();
                var sql = connection.createStatement()) {
            sql.execute("INSERT INTO fsis_table_mappings VALUES('S.A','S.B','[]')");
            assertEquals(
                    "S.B",
                    repository
                            .loadTableNameMapper(
                                    () -> {
                                        throw new AssertionError("Do not replace SQL seed");
                                    })
                            .mappedTable("S.A"));
            assertEquals("S.B", repository.loadState(false).catalog().mapper().mappedTable("S.A"));
            assertEquals(0, catalogCount(source));
            assertEquals(0, repository.revision().catalogVersion());
        }
    }

    @Test
    public void testInitializesNamesAtomicallyWithoutRequiringMappings() throws Exception {
        SQLiteDataSource source = source();
        try (var repository =
                        com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                                source, "sqlite", "");
                var connection = source.getConnection();
                var sql = connection.createStatement()) {
            var seed =
                    new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty())
                            .merge(
                                    Map.of(
                                            "format_version",
                                            1,
                                            "names",
                                            List.of(
                                                    Map.of(
                                                            "source_type",
                                                            "east",
                                                            "table_name_en",
                                                            "A",
                                                            "table_name_cn",
                                                            "表",
                                                            "field_name_en",
                                                            "ID",
                                                            "field_name_cn",
                                                            "编号"))));
            sql.execute(
                    "CREATE TRIGGER fail_release BEFORE INSERT ON catalog_releases BEGIN SELECT RAISE(ABORT,'seed failure'); END");
            var before = repository.revision();
            assertThrows(LineageStorageException.class, () -> repository.initializeCatalog(seed));
            assertEquals(before, repository.revision());
            assertEquals(0, catalogCount(source));
            sql.execute("DROP TRIGGER fail_release");
            assertEquals(1, repository.initializeCatalog(seed));
            assertEquals(1, repository.loadState(false).catalog().dictionary().entries().size());
            assertTrue(repository.loadTableNameMapper(TableNameMapper::empty).mappings().isEmpty());
        }
    }

    private int catalogCount(SQLiteDataSource source) throws Exception {
        try (var connection = source.getConnection();
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT count(*) FROM catalog_releases")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private SQLiteDataSource source() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        return source;
    }
}
