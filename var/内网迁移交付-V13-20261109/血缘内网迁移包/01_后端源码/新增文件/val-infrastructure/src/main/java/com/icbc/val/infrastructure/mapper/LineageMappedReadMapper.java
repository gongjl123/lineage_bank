package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 已发布映射投影的有界查询；物理表名由仓储白名单提供。 */
@Mapper
public interface LineageMappedReadMapper {
    Integer formatVersion(@Param("table") String table);
    String resolve(@Param("aliases") String aliases, @Param("id") String id);
    long searchCount(@Param("entities") String entities, @Param("query") LineageNodeSearchDO query, @Param("sqlite") boolean sqlite, @Param("records") String records, @Param("tag") String tag);
    List<LineageProjectionEntity> searchSizes(@Param("entities") String entities, @Param("query") LineageNodeSearchDO query, @Param("sqlite") boolean sqlite, @Param("records") String records, @Param("tag") String tag);
    long assetCount(@Param("entities") String entities, @Param("raw") String raw, @Param("aliases") String aliases,
            @Param("query") LineageNodeSearchDO query, @Param("selected") String selected, @Param("sqlite") boolean sqlite);
    List<LineageProjectionEntity> assetSizes(@Param("entities") String entities, @Param("raw") String raw, @Param("aliases") String aliases,
            @Param("query") LineageNodeSearchDO query, @Param("selected") String selected, @Param("sqlite") boolean sqlite);
    long neighborCount(@Param("edges") String edges, @Param("query") LineageNeighborQueryDO query);
    List<LineageProjectionEntity> neighborSizes(@Param("edges") String edges, @Param("query") LineageNeighborQueryDO query, @Param("sqlite") boolean sqlite);
}
