package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.query.LineageDocumentQueryDO;
import com.icbc.val.infrastructure.entity.*;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 物理表名仅由仓储白名单生成，所有用户条件使用绑定参数。 */
@Mapper
public interface LineageDocumentReadMapper {
    long count(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("query") LineageDocumentQueryDO query,@Param("sqlite") boolean sqlite);
    long allCount(@Param("documents") String documents);
    long legacyCount(@Param("documents") String documents,@Param("payloads") String payloads,@Param("sqlite") boolean sqlite);
    List<LineageProjectionEntity> sizes(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("query") LineageDocumentQueryDO query,@Param("sqlite") boolean sqlite);
    List<LineageDocumentManifestEntity> manifests(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("ids") List<String> ids,@Param("sqlite") boolean sqlite);
    LineageProjectionEntity contentSize(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("id") String id,@Param("original") boolean original,@Param("sqlite") boolean sqlite);
    LineageDocumentContentEntity content(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("id") String id,@Param("original") boolean original);
    List<LineageProjectionEntity> storedSizes(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("ids") List<String> ids,@Param("sqlite") boolean sqlite);
    List<LineageStoredDocumentEntity> storedRows(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("ids") List<String> ids);
    List<LineageProjectionEntity> matchSizes(@Param("documents") String documents,@Param("payloads") String payloads,
               @Param("match") com.icbc.val.domain.model.lineage.query.LineageDocumentMatchDO match,@Param("sqlite") boolean sqlite);
    LineageReadTotalsEntity hashTotals(@Param("documents") String documents);
    List<LineageDocumentHashEntity> hashes(@Param("documents") String documents,@Param("limit") int limit);
    List<LineagePublicationEntryEntity> publicationSizes(@Param("documents") String documents,@Param("payloads") String payloads,
            @Param("sqlite") boolean sqlite,@Param("limit") int limit);
}
