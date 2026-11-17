package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.entity.LineageFileContentEntity;
import org.apache.ibatis.annotations.Param;

public interface LineageFileMapper {
    int insert(@Param("table") String table, @Param("owners") String owners,
               @Param("ownerKind") String ownerKind, @Param("ownerId") String ownerId,
               @Param("key") String key, @Param("content") byte[] content);
    LineageFileContentEntity select(@Param("table") String table, @Param("key") String key);
    int delete(@Param("table") String table, @Param("key") String key);
    int deleteOwner(@Param("table") String table, @Param("ownerKind") String ownerKind,
                    @Param("ownerId") String ownerId);
}
