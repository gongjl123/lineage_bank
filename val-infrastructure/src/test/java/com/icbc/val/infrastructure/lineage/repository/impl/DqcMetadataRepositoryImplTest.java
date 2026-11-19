package com.icbc.val.infrastructure.lineage.repository.impl;

import org.junit.Assert;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.infrastructure.entity.LineageDqcColumnEntity;
import com.icbc.val.infrastructure.entity.LineageDqcTableEntity;
import com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class DqcMetadataRepositoryImplTest {
    @Mock private SqlSessionTemplate sessions;
    @Mock private LineageDqcMetadataMapper mapper;
    @Mock private PlatformTransactionManager transactions;
    private DqcMetadataRepositoryImpl repository;

    @Before
    public void setUp() {
        when(sessions.getMapper(LineageDqcMetadataMapper.class)).thenReturn(mapper);
        repository = new DqcMetadataRepositoryImpl(sessions, transactions, "host", false, 7);
    }

    @Test
    public void testLoadConvertsNamesWithinOneReadOnlyRepeatableTransaction() {
        var status = new SimpleTransactionStatus();
        when(transactions.getTransaction(any())).thenReturn(status);
        when(mapper.selectTables("\"host\"."))
                .thenReturn(
                        List.of(
                                new LineageDqcTableEntity(
                                        "9007199254740993", "FSIS", "YBT", "T", "业务表", "v1", "Y")));
        when(mapper.selectColumns("\"host\"."))
                .thenReturn(
                        List.of(
                                new LineageDqcColumnEntity(
                                        "1", "9007199254740993", "ID", "业务编号", "v1")));
        var catalog = repository.load();
        Assert.assertTrue(catalog.enabled());
        Assert.assertEquals("业务表", catalog.lookup("FSIS", "YBT.T").get("chinese_name"));
        Assert.assertEquals("业务编号", catalog.lookup("FSIS", "YBT.T::ID").get("chinese_name"));
        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        Assert.assertTrue(definition.getValue().isReadOnly());
        Assert.assertEquals(
                TransactionDefinition.ISOLATION_REPEATABLE_READ,
                definition.getValue().getIsolationLevel());
        Assert.assertEquals(7, definition.getValue().getTimeout());
        verify(transactions).commit(status);
        verify(mapper).selectTables("\"host\".");
        verify(mapper).selectColumns("\"host\".");
        verifyNoMoreInteractions(mapper);
    }

    @Test
    public void testApplicationsFiltersInvalidNamesAndUsesCurrentMapperResult() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(mapper.selectApplications("\"host\"."))
                .thenReturn(List.of("FSIS", "", "X".repeat(101), "CORE"), List.of("NEW"));
        Assert.assertEquals(List.of("FSIS", "CORE"), repository.applications());
        Assert.assertEquals(List.of("NEW"), repository.applications());
    }

    @Test
    public void testReadFailuresRollBackAndPreserveCause() {
        var status = new SimpleTransactionStatus();
        when(transactions.getTransaction(any())).thenReturn(status);
        var failure = new IllegalStateException("unavailable");
        when(mapper.selectTables(anyString())).thenThrow(failure);
        when(mapper.selectApplications(anyString())).thenThrow(failure);
        Assert.assertSame(
                failure,
                Assert.assertThrows(LineageStorageException.class, repository::load).getCause());
        Assert.assertSame(
                failure,
                Assert.assertThrows(LineageStorageException.class, repository::applications)
                        .getCause());
        verify(transactions, times(2)).rollback(status);
        verify(transactions, never()).commit(any());
    }

    @Test
    public void testInvalidConfigurationFailsBeforeAnyDatabaseQuery() {
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new DqcMetadataRepositoryImpl(sessions, transactions, "host;DROP", false, 1));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new DqcMetadataRepositoryImpl(sessions, transactions, "host", false, 0));
        verifyZeroInteractions(mapper, transactions);
    }
}
