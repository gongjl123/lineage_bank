package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.common.exception.LineageStorageException;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import static org.junit.Assert.*;

public class DqcMetadataRepositoryImplIntegrationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testApplicationsReadsOnlyCurrentTableDeduplicatesAndDetectsChanges()
            throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temp.newFile().getAbsolutePath());
        var repository =
                new DqcMetadataRepositoryImpl(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                source),
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                source),
                        "main",
                        true,
                        5);
        assertThrows(LineageStorageException.class, repository::applications);
        try (var connection = source.getConnection();
                var query = connection.createStatement()) {
            query.execute("CREATE TABLE dqc_obj_table(belong_app TEXT,is_use TEXT)");
            query.execute(
                    "INSERT INTO dqc_obj_table VALUES (' APP ','Y'),('APP','Y'),('OTHER',NULL),"
                            + "('DISABLED','N'),('INVALID_STATUS','?'),('', 'Y'),(NULL,'Y'),('"
                            + "X".repeat(101)
                            + "','Y')");
        }
        assertEquals(java.util.List.of("APP", "OTHER"), repository.applications());
        try (var connection = source.getConnection();
                var query = connection.createStatement()) {
            query.execute("DELETE FROM dqc_obj_table WHERE TRIM(belong_app)='APP'");
            query.execute("INSERT INTO dqc_obj_table VALUES ('NEW','y')");
        }
        assertEquals(java.util.List.of("NEW", "OTHER"), repository.applications());
    }

    @Test
    public void testHostPoolConnectionStateIsRestoredAfterSnapshotRead() throws Exception {
        var source = org.mockito.Mockito.mock(javax.sql.DataSource.class);
        var connection = org.mockito.Mockito.mock(java.sql.Connection.class);
        org.mockito.Mockito.when(source.getConnection()).thenReturn(connection);
        org.mockito.Mockito.when(connection.getAutoCommit()).thenReturn(true);
        org.mockito.Mockito.when(connection.getTransactionIsolation())
                .thenReturn(java.sql.Connection.TRANSACTION_READ_COMMITTED);
        var sessions = org.mockito.Mockito.mock(org.mybatis.spring.SqlSessionTemplate.class);
        var mapper =
                org.mockito.Mockito.mock(
                        com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper.class);
        org.mockito.Mockito.when(
                        sessions.getMapper(
                                com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper.class))
                .thenReturn(mapper);
        org.mockito.Mockito.when(mapper.selectTables(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(
                        call -> {
                            assertTrue(
                                    org.springframework.transaction.support
                                            .TransactionSynchronizationManager
                                            .isActualTransactionActive());
                            assertSame(
                                    connection,
                                    org.springframework.jdbc.datasource.DataSourceUtils
                                            .getConnection(source));
                            return java.util.List.of();
                        });
        var manager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
        var repository =
                new com.icbc.val.infrastructure.config.LineageStorageConfig()
                        .dqcMetadataRepository(sessions, manager, "host", "gaussdb", 7);
        assertTrue(repository.load().enabled());
        org.mockito.Mockito.verify(connection).setReadOnly(true);
        org.mockito.Mockito.verify(connection)
                .setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
        org.mockito.Mockito.verify(connection).commit();
        org.mockito.Mockito.verify(connection).setAutoCommit(true);
        org.mockito.Mockito.verify(connection).setReadOnly(false);
        org.mockito.Mockito.verify(connection)
                .setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
        org.mockito.Mockito.verify(connection).close();
    }

    @Test
    public void testReadsExistingTablesDetectsDeletesAndNeverWritesDqc() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temp.newFile().getAbsolutePath());
        var repository =
                new DqcMetadataRepositoryImpl(
                        com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(
                                source),
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                source),
                        "",
                        true,
                        5);
        assertThrows(LineageStorageException.class, repository::load);
        try (var connection = source.getConnection();
                var query = connection.createStatement()) {
            query.execute(
                    "CREATE TABLE dqc_obj_table(id BIGINT PRIMARY KEY,belong_app TEXT,db_schema TEXT,table_en_name TEXT,table_cn_name TEXT,table_version TEXT,is_use TEXT)");
            query.execute(
                    "CREATE TABLE dqc_obj_column(id BIGINT PRIMARY KEY,table_id BIGINT,column_en_name TEXT,column_cn_name TEXT,column_version TEXT)");
            query.execute(
                    "INSERT INTO dqc_obj_table VALUES(9007199254740993,'APP','db@s','T','表','v1','Y')");
            query.execute("INSERT INTO dqc_obj_column VALUES(1,9007199254740993,'ID','编号','v1')");
        }
        var first = repository.load();
        assertEquals("编号", first.lookup("APP", "s.t::id").get("chinese_name"));
        assertEquals(
                first.fingerprint(),
                new DqcMetadataRepositoryImpl(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis
                                        .sessions(source),
                                new org.springframework.jdbc.datasource
                                        .DataSourceTransactionManager(source),
                                "main",
                                true,
                                5)
                        .load()
                        .fingerprint());
        try (var connection = source.getConnection();
                var query = connection.createStatement()) {
            query.execute("DELETE FROM dqc_obj_column");
        }
        assertNotEquals(first.fingerprint(), repository.load().fingerprint());
        assertEquals("unmatched", repository.load().lookup("APP", "s.t::id").get("name_status"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DqcMetadataRepositoryImpl(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis
                                        .sessions(source),
                                new org.springframework.jdbc.datasource
                                        .DataSourceTransactionManager(source),
                                "x;DROP",
                                true,
                                1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DqcMetadataRepositoryImpl(
                                com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis
                                        .sessions(source),
                                new org.springframework.jdbc.datasource
                                        .DataSourceTransactionManager(source),
                                "",
                                true,
                                0));
    }
}
