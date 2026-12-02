package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.icbc.val.common.PlainPage;

/** 资产直接关系摘要；统计数量与关系分页分别返回，不把当前页条数当作完整关系总数。 */
public record AssetLineageSummaryDTO(
        LineageNodeDTO table,
        @JsonAlias("has_lineage") boolean hasLineage,
        @JsonAlias("upstream_count") long upstreamCount,
        @JsonAlias("downstream_count") long downstreamCount,
        @JsonAlias("direct_relation_count") long directRelationCount,
        @JsonAlias("field_count") long fieldCount,
        @JsonAlias("related_field_count") long relatedFieldCount,
        PlainPage<AssetLineageRelationDTO> relations) { }
