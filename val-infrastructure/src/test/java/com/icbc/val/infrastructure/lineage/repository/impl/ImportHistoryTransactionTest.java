package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.LineageSharedRecordDO;
import com.icbc.val.infrastructure.entity.ImportHistoryTables;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.Before;
import org.junit.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import static org.mockito.Mockito.*;

public class ImportHistoryTransactionTest {
    private final DataSource dataSource = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement statement = mock(PreparedStatement.class);
    private ImportHistoryWriter writer;

    @Before
    public void setUp() throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setMapperLocations(new ClassPathResource("mybatis/mapper/LineageHistoryWriteMapper.xml"));
        var sessions = new SqlSessionTemplate(factory.getObject());
        writer = new ImportHistoryWriter(new ObjectMapper(), new ImportHistoryTables(name -> "lineage_" + name), sessions, 7);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
    }

    @Test
    public void testBatchUsesCallerConnectionAndCoordinationTimeout() throws Exception {
        var data = Map.<String, Object>of("operation", "import", "dry_run", false, "started_at", 120L, "total", 4, "actor", "operator");
        writer.created(connection, new LineageSharedRecordDO("jobs", "batch", 1, data, 0, 0, 0));
        verify(statement, atLeastOnce()).setQueryTimeout(7);
        verify(statement, never()).setQueryTimeout(intThat(seconds -> seconds != 7));
        verify(statement).setString(1, "batch");
        verify(statement).setString(3, "operator");
        verify(statement).addBatch();
        verify(statement).executeBatch();
        verify(connection, never()).commit();
        verify(connection, never()).rollback();
        verify(connection, never()).close();
        verify(dataSource, never()).getConnection();
    }

    @Test
    public void testAlreadyFinalizedBatchDoesNotRewriteFileOutcomes() throws Exception {
        when(statement.executeBatch()).thenReturn(new int[]{0});
        var data = Map.<String, Object>of("operation", "import", "status", "succeeded");
        writer.finished(connection, new LineageSharedRecordDO("jobs", "batch", 3, data, 0, 0, 0));
        verify(connection).prepareStatement(contains("UPDATE lineage_import_batch"));
        verify(connection, times(1)).prepareStatement(anyString());
        verify(statement).executeBatch();
        verify(connection, never()).commit();
    }
}
