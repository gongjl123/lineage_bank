package com.icbc.val.infrastructure.mapper;

import com.icbc.val.domain.model.lineage.query.LineageRecordQueryDO;
import com.icbc.val.infrastructure.entity.LineageRecordMetricsEntity;
import com.icbc.val.infrastructure.entity.LineageProjectionEntity;
import com.icbc.val.infrastructure.entity.LineageCodeCountEntity;
import com.icbc.val.infrastructure.entity.LineageQueryDetailEntity;
import com.icbc.val.domain.model.lineage.query.LineageBusinessQueryDO;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LineageRecordReadMapper {
    LineageRecordMetricsEntity metrics(@Param("table") String table, @Param("query") LineageRecordQueryDO query,
            @Param("business") LineageBusinessQueryDO business,@Param("evidenceMode") String evidenceMode);
    List<LineageProjectionEntity> sizes(@Param("table") String table, @Param("contents") String contents, @Param("orders") String orders, @Param("query") LineageRecordQueryDO query, @Param("sqlite") boolean sqlite,
            @Param("business") LineageBusinessQueryDO business,@Param("evidenceMode") String evidenceMode);
    List<LineageQueryDetailEntity> details(@Param("table") String table, @Param("contents") String contents, @Param("ids") List<String> ids);
    List<LineageCodeCountEntity> statusCounts(@Param("table") String table,@Param("query") LineageRecordQueryDO query);
}
