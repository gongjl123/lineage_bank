package com.icbc.val.infrastructure.config;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageJdbcFixture;
import com.icbc.val.infrastructure.mapper.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageStorageConfigTest {
    @Test
    public void testBeansReuseHostDataSourceAndResolveCurrentSchema() throws Exception {
        var jdbc = new LineageJdbcFixture();
        var config = new LineageStorageConfig();
        var repository =
                config.lineageRepository(
                        jdbc.source, jdbc.sessions, jdbc.transactions, "gaussdb", "");
        Assert.assertEquals("gaussdb", repository.backend());
        Assert.assertNotNull(
                config.lineageReadRepository(
                        jdbc.source,
                        jdbc.sessions,
                        jdbc.transactions,
                        "gaussdb",
                        "host",
                        config.lineageReadLimits(100, 1024, 5)));
        Assert.assertNotNull(
                config.dqcMetadataRepository(
                        jdbc.sessions, jdbc.transactions, "host", "gaussdb", 5));
        verify(jdbc.connection).getSchema();
        Assert.assertTrue(config.tableNameMapperSeed().mappings().isEmpty());
        var mocked = mock(LineageRepository.class);
        when(mocked.loadNameDictionary(any()))
                .thenAnswer(
                        call ->
                                ((java.util.function.Supplier<NameDictionary>) call.getArgument(0))
                                        .get());
        Assert.assertTrue(config.nameDictionarySeed(mocked).entries().isEmpty());
        Assert.assertEquals(
                LineagePublicationLimitsDO.defaults(),
                config.lineagePublicationLimits(5000, 536870912, 500000, 2000000, 3600));
        repository.close();
        verify(jdbc.source, atLeastOnce()).getConnection();
    }

    @Test
    public void testInvalidHostPrefixFailsBeforeCreatingRepositories() throws Exception {
        var jdbc = new LineageJdbcFixture();
        var config = new LineageStorageConfig();
        var prefix = LineageStorageConfig.class.getDeclaredField("tablePrefix");
        prefix.setAccessible(true);
        prefix.set(config, "");
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        config.lineageRepository(
                                jdbc.source, jdbc.sessions, jdbc.transactions, "gaussdb", "host"));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () ->
                        config.lineageReadRepository(
                                jdbc.source,
                                jdbc.sessions,
                                jdbc.transactions,
                                "gaussdb",
                                "host",
                                config.lineageReadLimits(100, 1024, 5)));
        verifyZeroInteractions(jdbc.source);
    }
}
