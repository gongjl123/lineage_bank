package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.infrastructure.entity.*;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LineageBusinessReadMapper {
    long count(@Param("table") String table,@Param("query") LineageNeighborQueryDO query,
            @Param("business") LineageBusinessQueryDO business,@Param("constrained") List<String> constrained,@Param("sqlite") boolean sqlite);
    List<LineageBusinessEdgeEntity> edges(@Param("table") String table,@Param("query") LineageNeighborQueryDO query,
            @Param("business") LineageBusinessQueryDO business,@Param("constrained") List<String> constrained,@Param("sqlite") boolean sqlite);
    List<LineageEdgeLinesEntity> lines(@Param("table") String table,@Param("query") LineageNeighborQueryDO query,
            @Param("business") LineageBusinessQueryDO business,@Param("constrained") List<String> constrained,
            @Param("pairs") List<LineageNeighborDO> pairs,@Param("sqlite") boolean sqlite);
    List<LineageProjectionEntity> nodeSizes(@Param("table") String table,@Param("business") LineageBusinessQueryDO business,
            @Param("ids") List<String> ids,@Param("sqlite") boolean sqlite);
}
