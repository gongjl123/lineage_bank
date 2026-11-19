package com.icbc.val.infrastructure.lineage.repository.impl;

import com.icbc.val.domain.model.lineage.repository.LineageFileRepository;
import com.icbc.val.infrastructure.mapper.LineageFileMapper;
import org.mybatis.spring.SqlSessionTemplate;

/** 文件内容与任务信息使用同一主数据源；每次只读取一份文件。 */
public final class LineageFileRepositoryImpl implements LineageFileRepository {
    private final LineageFileMapper mapper;
    private final String table;
    private final String owners;

    public LineageFileRepositoryImpl(SqlSessionTemplate sessions, String table, String owners) {
        this.mapper = sessions.getMapper(LineageFileMapper.class);
        this.table = table;
        this.owners = owners;
    }

    @Override
    public void save(String ownerKind, String ownerId, String key, byte[] content) {
        if (mapper.insert(table, owners, ownerKind, ownerId, key, content) != 1) {
            throw new IllegalStateException("上传会话或导入任务已结束，请重新上传。");
        }
    }

    @Override
    public byte[] read(String key) throws java.io.IOException {
        var file = mapper.select(table, key);
        if (file == null) {
            throw new java.io.FileNotFoundException("暂存文件不存在或已清理，请重新上传。");
        }
        return file.content();
    }

    @Override
    public void delete(String key) {
        mapper.delete(table, key);
    }

    @Override
    public void deleteOwner(String ownerKind, String ownerId) {
        mapper.deleteOwner(table, ownerKind, ownerId);
    }
}
