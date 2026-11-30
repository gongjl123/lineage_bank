package com.icbc.val.api.lineage;

import com.icbc.val.domain.model.lineage.query.LineageTraversalDO;

import com.icbc.val.api.lineage.param.*;
import com.icbc.val.api.lineage.dto.*;
import com.icbc.val.api.lineage.param.AssetLineageTableParam;

/** 内网资产的只读查询入口；调用方提供业务标识，由服务解析内部图节点身份。 */
public interface AssetLineageQueryService {
    /** 按英文表名及可选应用/schema 查找候选；同名表不自动任选一张。 */
    AssetLineageResolutionDTO resolve(AssetLineagePageParam param);

    AssetUpstreamTablesDTO upstreamTables(String application, String tableName, int maxTables);

    /** 身份唯一后返回直接上下游摘要；未匹配或多候选时返回解析状态。 */
    AssetLineageResultDTO<AssetLineageSummaryDTO> summary(AssetLineagePageParam param);

    /** 先解析表身份，再按可选字段名查询指定方向的血缘图。 */
    AssetLineageResultDTO<LineageGraphDTO> graph(
            AssetLineageTableParam identity,
            String fieldName,
            String direction,
            LineageTraversalDO traversalOptions);

    /** 查询唯一资产及字段对应的业务标签分页。 */
    AssetLineageResultDTO<LineageBusinessTagsDTO> businessTags(AssetLineageTagQueryParam param);

    AssetLineageResultDTO<LineageBusinessGraphDTO> businessLineage(
            AssetLineageTableParam identity,
            String fieldName,
            String tag,
            String direction,
            LineageTraversalDO traversalOptions,
            String scopeMode);
}
