package com.icbc.val.api.lineage.dto;

import com.icbc.val.common.PlainPage;

/** 资产直接关系摘要；统计数量与关系分页分别返回，不把当前页条数当作完整关系总数。 */
public record AssetLineageSummaryDTO(
        LineageNodeDTO table,
        @com.fasterxml.jackson.annotation.JsonAlias("has_lineage") boolean hasLineage,
        @com.fasterxml.jackson.annotation.JsonAlias("upstream_count") long upstreamCount,
        @com.fasterxml.jackson.annotation.JsonAlias("downstream_count") long downstreamCount,
        @com.fasterxml.jackson.annotation.JsonAlias("direct_relation_count") long directRelationCount,
        @com.fasterxml.jackson.annotation.JsonAlias("field_count") long fieldCount,
        @com.fasterxml.jackson.annotation.JsonAlias("related_field_count") long relatedFieldCount,
        PlainPage<AssetLineageRelationDTO> relations) { }
