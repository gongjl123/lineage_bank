package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.entity.LineageDqcTableEntity;
import com.icbc.val.infrastructure.entity.LineageDqcColumnEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

/** schemaPrefix 只由仓储校验后的配置生成，不接收资产查询的 dbSchema。 */
@Mapper
public interface LineageDqcMetadataMapper {
    List<String> selectApplications(@Param("schemaPrefix") String schemaPrefix);
    List<LineageDqcTableEntity> selectTables(@Param("schemaPrefix") String schemaPrefix);
    List<LineageDqcColumnEntity> selectColumns(@Param("schemaPrefix") String schemaPrefix);
}
