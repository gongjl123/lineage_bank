package com.icbc.val.infrastructure.mapper;

import com.icbc.val.infrastructure.entity.LineageImportDetailEntity;
import com.icbc.val.infrastructure.entity.LineageImportDocumentEntity;
import com.icbc.val.infrastructure.entity.LineageImportIssueEntity;
import com.icbc.val.infrastructure.entity.LineageImportRecordEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;
import java.util.List;

/** 导入比较与投影清理；表名由仓储配置和内部固定表名生成，调用必须在发布事务内。 */
@Mapper
public interface LineageImportMapper {
    void selectDocumentKeys(@Param("table") String table, ResultHandler<LineageImportDocumentEntity> handler);
    void selectProjectionSignatures(@Param("table") String table, @Param("serverDigest") boolean serverDigest,
            ResultHandler<LineageImportDetailEntity> handler);
    List<LineageImportDetailEntity> selectProjectionDetails(@Param("table") String table, @Param("ids") List<String> ids);
    void selectOwnedProjectionIds(@Param("table") String table, @Param("ids") List<String> ids,
            ResultHandler<String> handler);
    void selectIssues(@Param("table") String table, ResultHandler<LineageImportIssueEntity> handler);
    boolean hasQueryRecords(@Param("table") String table);
    List<LineageImportRecordEntity> selectQueryRecords(@Param("table") String table, @Param("ids") List<String> ids,
            @Param("serverDigest") boolean serverDigest);
    int deleteQueryRecords(@Param("table") String table, @Param("ids") List<String> ids);
    int clearProjection(@Param("table") String table);
    List<String> selectContentIds(@Param("table") String table, @Param("ids") List<String> ids);
    int deleteUnusedContents(@Param("table") String table, @Param("records") String records);
}
