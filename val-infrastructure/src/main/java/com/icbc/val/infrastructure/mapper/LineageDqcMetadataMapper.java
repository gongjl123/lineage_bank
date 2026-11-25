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
    List<String> searchTables(@Param("schemaPrefix") String schemaPrefix, @Param("pattern") String pattern, @Param("limit") int limit);
    List<String> searchColumns(@Param("schemaPrefix") String schemaPrefix, @Param("pattern") String pattern, @Param("limit") int limit);
    List<LineageDqcTableEntity> lookupTables(@Param("schemaPrefix") String schemaPrefix,
            @Param("names") List<String> names, @Param("limit") int limit);
    List<LineageDqcColumnEntity> lookupColumns(@Param("schemaPrefix") String schemaPrefix,
            @Param("tables") List<String> tables, @Param("names") List<String> names, @Param("limit") int limit);
    List<LineageDqcTableEntity> selectTables(@Param("schemaPrefix") String schemaPrefix);
    List<LineageDqcColumnEntity> selectColumns(@Param("schemaPrefix") String schemaPrefix);
}
