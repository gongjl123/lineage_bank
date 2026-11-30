package com.icbc.val.infrastructure.config;

import com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO;
import com.icbc.val.infrastructure.lineage.repository.LineageStorageSettings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.domain.model.lineage.repository.LineageReadRepository;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.repository.impl.DqcMetadataRepositoryImpl;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 血缘存储配置：直接复用内网 primaryDataSource，连接池生命周期由原配置管理。 */
@Configuration
public class LineageStorageConfig {

    @Bean
    public LineagePublicationLimitsDO lineagePublicationLimits(
            @Value("${lineage.publication.max-documents:5000}") int documents,
            @Value("${lineage.publication.max-payload-bytes:536870912}") long bytes,
            @Value("${lineage.publication.max-derivations:500000}") long derivations,
            @Value("${lineage.publication.max-relations:2000000}") long relations,
            @Value("${lineage.publication.max-calculation-seconds:3600}") int seconds) {
        return new LineagePublicationLimitsDO(documents, bytes, derivations, relations, seconds);
    }

    @Value("${lineage.database.table-prefix:lineage_}")
    private String tablePrefix = "lineage_";

    @Value("${lineage.catalog.dqc-enabled:true}")
    private boolean currentNames;

    @Value("${lineage.catalog.dqc-schema:}")
    private String namesSchema = "";

    @Value("${lineage.database.managed-data-source:true}")
    private boolean managedDataSource = true;

    @Value("${lineage.database.coordination.query-timeout-seconds:5}")
    private int coordinationQuerySeconds = 5;

    @Value("${lineage.database.coordination.network-timeout-millis:10000}")
    private int coordinationNetworkMillis = 10000;

    @Bean(destroyMethod = "")
    public LineageRepositoryImpl lineageRepository(
            @Qualifier("primaryDataSource") DataSource lineageDataSource,
            @Qualifier("sqlSessionTemplate") org.mybatis.spring.SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager transactions,
            @Value("${lineage.database.backend:gaussdb}") String backend,
            @Value("${lineage.database.schema:}") String schema) {
        if (managedDataSource && tablePrefix.isBlank()) {
            throw new IllegalArgumentException(
                    "Host-managed lineage storage requires a non-empty table prefix");
        }
        schema = resolveSchema(lineageDataSource, backend, schema);
        return new LineageRepositoryImpl(
                lineageDataSource,
                sessions,
                transactions,
                new LineageStorageSettings(
                        backend, schema, new ObjectMapper().findAndRegisterModules(), tablePrefix),
                false,
                coordinationQuerySeconds,
                coordinationNetworkMillis);
    }

    @Bean
    public com.icbc.val.domain.model.lineage.repository.LineageImportHistory lineageImportHistory(
            LineageRepositoryImpl repository) {
        return repository.importHistory();
    }

    @Bean
    public LineageReadLimitsDO lineageReadLimits(
            @Value("${lineage.query.max-read-rows:10000}") int maxRows,
            @Value("${lineage.query.max-read-bytes:16777216}") long maxBytes,
            @Value("${lineage.query.timeout-seconds:30}") int timeoutSeconds) {
        return new LineageReadLimitsDO(maxRows, maxBytes, timeoutSeconds);
    }

    @Bean
    public LineageReadRepository lineageReadRepository(
            @Qualifier("primaryDataSource") DataSource source,
            @Qualifier("sqlSessionTemplate") org.mybatis.spring.SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager transactions,
            @Value("${lineage.database.backend:gaussdb}") String backend,
            @Value("${lineage.database.schema:}") String schema,
            LineageReadLimitsDO limits) {
        if (managedDataSource && tablePrefix.isBlank()) {
            throw new IllegalArgumentException(
                    "Host-managed lineage storage requires a non-empty table prefix");
        }
        schema = resolveSchema(source, backend, schema);
        var repository = new LineageReadRepositoryImpl(
                source,
                sessions,
                transactions,
                backend,
                schema,
                tablePrefix,
                limits);
        repository.useCurrentMappings(source);
        if (currentNames) {
            repository.useCurrentNames(sessions, namesSchema);
        }
        return repository;
    }

    private String resolveSchema(DataSource source, String backend, String schema) {
        if (!"gaussdb".equalsIgnoreCase(backend) || !schema.isBlank()) {
            return schema;
        }
        if (!managedDataSource) {
            return "lineage";
        }
        try (var connection = source.getConnection()) {
            String currentSchema = connection.getSchema();
            if (currentSchema == null || currentSchema.isBlank()) {
                throw new LineageStorageException("Host database has no current schema");
            }
            return currentSchema;
        } catch (java.sql.SQLException failure) {
            throw new LineageStorageException("Cannot resolve host database schema", failure);
        }
    }

    @Bean
    @ConditionalOnProperty(
            name = "lineage.catalog.dqc-enabled",
            havingValue = "true",
            matchIfMissing = true)
    public DqcMetadataRepository dqcMetadataRepository(
            @Qualifier("sqlSessionTemplate") org.mybatis.spring.SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager transactions,
            @Value("${lineage.catalog.dqc-schema:}") String schema,
            @Value("${lineage.database.backend:gaussdb}") String backend,
            @Value("${lineage.catalog.dqc-query-timeout-seconds:30}") int timeout) {
        return new DqcMetadataRepositoryImpl(
                sessions, transactions, schema, "sqlite".equalsIgnoreCase(backend), timeout);
    }

    @Bean
    public TableNameMapper tableNameMapperSeed() {
        // 这里只提供空的缺省值，实际映射由当前任务读取，不作为单例 Bean 常驻。
        return TableNameMapper.empty();
    }

    @Bean
    public NameDictionary nameDictionarySeed(LineageRepository repository) {
        return repository.loadNameDictionary(NameDictionary::empty);
    }
}
