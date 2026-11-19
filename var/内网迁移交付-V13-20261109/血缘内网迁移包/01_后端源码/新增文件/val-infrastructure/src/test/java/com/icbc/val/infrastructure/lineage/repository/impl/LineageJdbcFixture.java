package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.infrastructure.mapper.*;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** JDBC 边界的固定返回值，不执行 SQL；每个测试显式设置读取结果并核对写入参数。 */
public final class LineageJdbcFixture {
    public final DataSource source = mock(DataSource.class);
    public final Connection connection = mock(Connection.class);
    public final SqlSessionTemplate sessions = mock(SqlSessionTemplate.class);
    public final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    public final LineageStorageMapper storage = mock(LineageStorageMapper.class);
    public final LineageImportMapper imports = mock(LineageImportMapper.class);
    public final LineageDocumentReadMapper documents = mock(LineageDocumentReadMapper.class);
    public final Map<String, PreparedStatement> prepared = new LinkedHashMap<>();
    public final Map<String, Object[][]> results = new HashMap<>();
    public final Map<String, Integer> updates = new HashMap<>();
    public DatabaseRevision revision = new DatabaseRevision("source", 1, 1, 0, "published");

    public LineageJdbcFixture() throws Exception {
        lenient().when(source.getConnection()).thenReturn(connection);
        lenient().when(connection.getSchema()).thenReturn("host");
        lenient()
                .when(connection.createStatement())
                .thenAnswer(
                        call -> {
                            Statement statement = mock(Statement.class);
                            lenient()
                                    .when(statement.executeQuery(anyString()))
                                    .thenAnswer(query -> rows(query.getArgument(0)));
                            return statement;
                        });
        lenient()
                .when(connection.prepareStatement(anyString()))
                .thenAnswer(
                        call -> {
                            String sql = call.getArgument(0);
                            if (!prepared.containsKey(sql)) {
                                PreparedStatement statement = mock(PreparedStatement.class);
                                lenient()
                                        .when(statement.executeQuery())
                                        .thenAnswer(query -> rows(sql));
                                lenient()
                                        .when(statement.executeUpdate())
                                        .thenAnswer(query -> updates.getOrDefault(sql, 1));
                                prepared.put(sql, statement);
                            }
                            return prepared.get(sql);
                        });
        var factory = mock(SqlSessionFactory.class);
        lenient().when(sessions.getSqlSessionFactory()).thenReturn(factory);
        lenient()
                .when(factory.getConfiguration())
                .thenReturn(
                        new Configuration(
                                new Environment("test", new JdbcTransactionFactory(), source)));
        lenient().when(sessions.getMapper(LineageStorageMapper.class)).thenReturn(storage);
        lenient().when(sessions.getMapper(LineageImportMapper.class)).thenReturn(imports);
        lenient().when(sessions.getMapper(LineageDocumentReadMapper.class)).thenReturn(documents);
        lenient()
                .when(sessions.getMapper(LineageFileMapper.class))
                .thenReturn(mock(LineageFileMapper.class));
        lenient()
                .when(transactions.getTransaction(any()))
                .thenAnswer(call -> new SimpleTransactionStatus());
        lenient()
                .when(storage.catalogVersion(anyString()))
                .thenAnswer(call -> revision.catalogVersion());
    }

    public LineageRepositoryImpl repository() {
        return new LineageRepositoryImpl(
                source,
                sessions,
                transactions,
                new LineageStorageSettings(
                        "gaussdb", "host", new ObjectMapper().findAndRegisterModules(), "lineage_"),
                false,
                5,
                10000);
    }

    public String table(String name) {
        return "\"host\".\"lineage_" + name + "\"";
    }

    private ResultSet rows(String sql) throws Exception {
        Object[][] values = results.get(sql);
        if (values == null) {
            if (sql.startsWith("SELECT version FROM")) {
                values = new Object[][] {{14}};
            } else if (sql.contains("clock_timestamp()")) {
                values = new Object[][] {{1000L}};
            } else if (sql.startsWith("SELECT fence FROM")) {
                values = new Object[][] {{7L}};
            } else if (sql.contains(table("data_state"))) {
                values =
                        new Object[][] {
                            {
                                revision.epoch(),
                                revision.revision(),
                                revision.documentRevision(),
                                revision.catalogVersion(),
                                revision.publicationId()
                            }
                        };
            } else if (sql.startsWith("SELECT COUNT(*)")) {
                values = new Object[][] {{0L, 0L}};
            } else if (sql.contains(table("shared_records"))
                    || sql.contains(table("operation_publications"))) {
                values = new Object[0][];
            } else {
                throw new AssertionError("Missing JDBC response: " + sql);
            }
        }
        Object[][] selected = values;
        AtomicInteger index = new AtomicInteger(-1);
        return mock(
                ResultSet.class,
                call -> {
                    String name = call.getMethod().getName();
                    if (name.equals("next")) {
                        return index.incrementAndGet() < selected.length;
                    }
                    if (List.of("getString", "getInt", "getLong").contains(name)) {
                        Object value = selected[index.get()][((Integer) call.getArgument(0)) - 1];
                        if (name.equals("getString")) {
                            return value == null ? null : value.toString();
                        }
                        if (name.equals("getInt")) {
                            return ((Number) value).intValue();
                        }
                        return ((Number) value).longValue();
                    }
                    return RETURNS_DEFAULTS.answer(call);
                });
    }
}
