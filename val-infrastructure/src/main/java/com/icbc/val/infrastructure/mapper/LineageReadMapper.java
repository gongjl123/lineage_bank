package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageProjectionQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.infrastructure.entity.LineageNeighborEntity;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import com.icbc.val.infrastructure.entity.LineageNodeMetricsEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 表名只接受仓储根据固定白名单和已校验配置生成的值。 */
@Mapper
public interface LineageReadMapper {
    DatabaseRevision revision(@Param("table") String table);
    long projectionCount(@Param("table") String table, @Param("query") LineageProjectionQueryDO query);
    List<LineageProjectionEntity> projectionSizes(@Param("table") String table,
            @Param("query") LineageProjectionQueryDO query, @Param("sqlite") boolean sqlite);
    List<LineageProjectionEntity> projectionDetails(@Param("table") String table, @Param("ids") List<String> ids);
    long neighborCount(@Param("entities") String entities, @Param("relations") String relations,
                       @Param("query") LineageNeighborQueryDO query, @Param("sqlite") boolean sqlite);
    List<LineageNeighborEntity> neighbors(@Param("entities") String entities, @Param("relations") String relations,
                                         @Param("query") LineageNeighborQueryDO query, @Param("sqlite") boolean sqlite);
    List<LineageNodeMetricsEntity> nodeMetrics(@Param("entities") String entities, @Param("relations") String relations,
            @Param("issues") String issues, @Param("query") LineageNeighborQueryDO query, @Param("sqlite") boolean sqlite);
    long nodeSearchCount(@Param("entities") String entities, @Param("query") LineageNodeSearchDO query, @Param("sqlite") boolean sqlite, @Param("records") String records, @Param("tag") String tag);
    List<LineageProjectionEntity> nodeSearchSizes(@Param("entities") String entities, @Param("query") LineageNodeSearchDO query, @Param("sqlite") boolean sqlite, @Param("records") String records, @Param("tag") String tag);
    long relatedFieldCount(@Param("entities") String entities, @Param("relations") String relations, @Param("id") String id);
}
