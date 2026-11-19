package com.icbc.val.domain.model.lineage.repository;

/** 导入文件暂存；任务只传递文件标识，处理时逐份读取内容。 */
public interface LineageFileRepository {
    void save(String ownerKind, String ownerId, String key, byte[] content);
    byte[] read(String key) throws java.io.IOException;
    void delete(String key);
    void deleteOwner(String ownerKind, String ownerId);
}
