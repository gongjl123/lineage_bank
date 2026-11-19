package com.icbc.val.start.local;

import com.icbc.val.common.exception.LineageStorageException;
import com.alibaba.druid.pool.DruidDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import javax.sql.DataSource;

/** 本地预览的数据源；增量迁入包排除此类，内网使用已有 primaryDataSource。 */
@Configuration
public class LineageLocalDataSourceConfig {
    @Bean(name = "sqlSessionTemplate")
    public org.mybatis.spring.SqlSessionTemplate sqlSessionTemplate(
            @org.springframework.beans.factory.annotation.Qualifier("primaryDataSource")
                    DataSource source) {
        return com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis.sessions(source);
    }

    @Bean(name = "transactionManager")
    public org.springframework.transaction.PlatformTransactionManager transactionManager(
            @org.springframework.beans.factory.annotation.Qualifier("primaryDataSource")
                    DataSource source) {
        return new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
    }

    @Value("${lineage.database.pool.max-active:8}")
    private int maxActive = 8;

    @Value("${lineage.database.pool.max-wait-millis:5000}")
    private long maxWaitMillis = 5000;

    @Value("${lineage.database.pool.validation-timeout-seconds:3}")
    private int validationTimeoutSeconds = 3;

    @Value("${lineage.database.connect-timeout-seconds:10}")
    private int connectTimeoutSeconds = 10;

    @Value("${lineage.database.socket-timeout-seconds:0}")
    private int socketTimeoutSeconds;

    @Value("${lineage.database.initialize-schema:false}")
    private boolean initializeSchema;

    @Value("${lineage.database.schema:}")
    private String schema = "";

    @Value("${lineage.database.table-prefix:}")
    private String tablePrefix = "";

    @Value("${lineage.catalog.mapping-file:}")
    private String mappingFile = "";

    @Value("${lineage.catalog.name-dictionary-file:}")
    private String nameDictionaryFile = "";

    @Bean(name = "primaryDataSource")
    public DataSource lineageDataSource(
            @Value("${lineage.database.backend:gaussdb}") String backend,
            @Value("${lineage.database.url}") String url,
            @Value("${lineage.database.username:}") String username,
            @Value("${lineage.database.password:}") String password) {
        if (!"gaussdb".equalsIgnoreCase(backend)) {
            throw new IllegalArgumentException("Unsupported database backend: " + backend);
        }
        DruidDataSource dataSource = new DruidDataSource();
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setInitialSize(1);
        dataSource.setMinIdle(1);
        if (maxActive < 1 || maxWaitMillis <= 0 || validationTimeoutSeconds <= 0
                || invalidJdbcTimeouts()) {
            throw new IllegalArgumentException("Invalid database connection limits");
        }
        // Druid 1.2.16 初始化时会将零替换为默认值，因此使用 -1
        // 表达显式关闭超时；下方 JDBC 属性的时间单位为秒。
        dataSource.setConnectTimeout(
                connectTimeoutSeconds == 0 ? -1 : connectTimeoutSeconds * 1000);
        dataSource.setSocketTimeout(socketTimeoutSeconds == 0 ? -1 : socketTimeoutSeconds * 1000);
        dataSource.setMaxActive(maxActive);
        dataSource.setMaxWait(maxWaitMillis);
        dataSource.setValidationQuery("SELECT 1");
        dataSource.setValidationQueryTimeout(validationTimeoutSeconds);
        java.util.Properties connection = new java.util.Properties();
        connection.setProperty("connectTimeout", Integer.toString(connectTimeoutSeconds));
        connection.setProperty("socketTimeout", Integer.toString(socketTimeoutSeconds));
        connection.setProperty("tcpKeepAlive", "true");
        if (!schema.isBlank()) {
            connection.setProperty("currentSchema", schema);
        }
        dataSource.setConnectProperties(connection);
        dataSource.setTestOnBorrow(true);
        dataSource.setTestWhileIdle(true);
        return prepare(dataSource, backend);
    }

    private boolean invalidJdbcTimeouts() {
        return invalidTimeoutSeconds(connectTimeoutSeconds) || invalidTimeoutSeconds(socketTimeoutSeconds);
    }

    private boolean invalidTimeoutSeconds(int seconds) {
        return seconds < 0 || seconds > Integer.MAX_VALUE / 1000;
    }

    private DataSource prepare(DataSource source, String backend) {
        if (!initializeSchema && mappingFile.isBlank() && nameDictionaryFile.isBlank()) {
            return source;
        }
        try {
            var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            try (var repository =
                    com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(
                            source, backend, schema, json, initializeSchema, tablePrefix, false)) {
                var loader = new LineageCatalogSeedLoader(json);
                var mappings =
                        repository.loadTableNameMapper(() -> loader.tableMappings(mappingFile));
                var names =
                        repository.loadNameDictionary(
                                () -> loader.nameDictionary(nameDictionaryFile));
                repository.initializeCatalog(
                        new com.icbc.val.domain.model.lineage.catalog.CatalogBundle(
                                mappings, names));
            }
            return source;
        } catch (RuntimeException failure) {
            if (source instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
    }
}
