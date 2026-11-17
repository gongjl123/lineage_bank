package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/** 血缘总体统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageStatsDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("column_edges") Long columnEdges,
        Long columns,
        Long constants,
        Map<String, Long> cycles,
        Long derivations,
        Long documents,
        Long entities,
        @com.fasterxml.jackson.annotation.JsonAlias("external_columns") Long externalColumns,
        @com.fasterxml.jackson.annotation.JsonAlias("external_tables") Long externalTables,
        @com.fasterxml.jackson.annotation.JsonAlias("issue_counts") Map<String, Long> issueCounts,
        Long issues,
        @com.fasterxml.jackson.annotation.JsonAlias("lineage_view") String lineageView,
        @com.fasterxml.jackson.annotation.JsonAlias("mapping_connectivity") LineageMappingConnectivityDTO mappingConnectivity,
        List<String> namespaces,
        @com.fasterxml.jackson.annotation.JsonAlias("original_counts") LineageOriginalCountsDTO originalCounts,
        Long relations,
        @com.fasterxml.jackson.annotation.JsonAlias("sql_analysis") LineageSqlStatisticsDTO sqlAnalysis,
        @com.fasterxml.jackson.annotation.JsonAlias("table_edges") Long tableEdges,
        Long tables
) { }
