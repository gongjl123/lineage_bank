package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.catalog.DqcColumn;
import com.icbc.val.domain.model.lineage.catalog.DqcMetadataCatalog;
import com.icbc.val.domain.model.lineage.catalog.DqcTable;
import com.icbc.val.domain.model.lineage.repository.DqcMetadataRepository;
import com.icbc.val.infrastructure.mapper.LineageDqcMetadataMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 两次 Mapper 查询参加同一个 Spring 可重复读事务，失败时不发布半份目录。 */
public final class DqcMetadataRepositoryImpl implements DqcMetadataRepository {
    private final LineageDqcMetadataMapper mapper;
    private final TransactionTemplate read;
    private final String prefix;

    public DqcMetadataRepositoryImpl(
            SqlSessionTemplate sessions,
            PlatformTransactionManager transactions,
            String schema,
            boolean sqlite,
            int timeout) {
        if (schema == null
                || (!schema.isBlank() && !schema.matches("[A-Za-z_][A-Za-z0-9_]*"))
                || timeout < 1) {
            throw new IllegalArgumentException("Invalid DQC schema or query timeout");
        }
        mapper = sessions.getMapper(LineageDqcMetadataMapper.class);
        prefix = schema.isBlank() ? "" : "\"" + schema + "\".";
        read = new TransactionTemplate(transactions);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setIsolationLevel(
                sqlite
                        ? TransactionDefinition.ISOLATION_SERIALIZABLE
                        : TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setReadOnly(!sqlite);
        read.setTimeout(timeout);
    }

    @Override
    public DqcMetadataCatalog load() {
        try {
            return read.execute(
                    status -> {
                        var tables =
                                mapper.selectTables(prefix).stream()
                                        .map(
                                                row ->
                                                        new DqcTable(
                                                                row.id(),
                                                                row.belongApp(),
                                                                row.dbSchema(),
                                                                row.tableEnName(),
                                                                row.tableCnName(),
                                                                row.tableVersion(),
                                                                row.isUse()))
                                        .toList();
                        var columns =
                                mapper.selectColumns(prefix).stream()
                                        .map(
                                                row ->
                                                        new DqcColumn(
                                                                row.id(),
                                                                row.tableId(),
                                                                row.columnEnName(),
                                                                row.columnCnName(),
                                                                row.columnVersion()))
                                        .toList();
                        return new DqcMetadataCatalog(true, tables, columns);
                    });
        } catch (RuntimeException error) {
            throw new LineageStorageException("无法读取 DQC 元数据，保留原有效目录", error);
        }
    }

    @Override
    public java.util.List<String> applications() {
        try {
            return read.execute(
                    status ->
                            mapper.selectApplications(prefix).stream()
                                    .filter(
                                            app -> {
                                                try {
                                                    DqcMetadataCatalog.application(app);
                                                    return true;
                                                } catch (IllegalArgumentException invalid) {
                                                    return false;
                                                }
                                            })
                                    .toList());
        } catch (RuntimeException error) {
            throw new LineageStorageException("无法读取 DQC 所属应用，请检查元数据来源", error);
        }
    }
}
