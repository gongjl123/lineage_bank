package com.icbc.val.api.lineage.dto;

import com.icbc.val.common.PlainPage;

/**
 * 资产身份解析结果；status 为 not_found、unique 或 ambiguous。
 * page 提供候选分页，只有唯一匹配时 selected 才表示可直接查询的目标表。
 */
public record AssetLineageResolutionDTO(
        String status,
        String tableEnName,
        @com.fasterxml.jackson.annotation.JsonAlias("belong_app") String belongApp,
        String dbSchema,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        PlainPage<LineageNodeDTO> page,
        LineageNodeDTO selected) { }
