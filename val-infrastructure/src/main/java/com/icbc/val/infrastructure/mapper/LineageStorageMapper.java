package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.entity.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

/** 所有物理表名均由仓储的固定白名单和配置校验生成。 */
@Mapper
public interface LineageStorageMapper {
    List<LineageDocumentEntity> documents(@Param("table") String table);
    org.apache.ibatis.cursor.Cursor<LineageDocumentEntity> publicationDocuments(@Param("table") String table);
    LineagePayloadEntity payload(@Param("table") String table, @Param("key") String key);
    LineageCatalogReleaseEntity catalogRelease(@Param("table") String table, @Param("version") long version);
    int deletePreviousCatalogs(@Param("table") String table, @Param("version") long version);
    List<LineageTableMappingEntity> mappings(@Param("table") String table);
    Long catalogVersion(@Param("table") String table);
    int advanceCatalog(@Param("table") String table, @Param("expected") long expected);
    int insertCatalog(@Param("table") String table, @Param("row") LineageCatalogReleaseEntity row);
    int clear(@Param("table") String table);
}
