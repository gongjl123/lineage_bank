package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/** 映射连通性统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingConnectivityDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("business_tables") Long businessTables,
        @com.fasterxml.jackson.annotation.JsonAlias("grouped_tables") Long groupedTables,
        @com.fasterxml.jackson.annotation.JsonAlias("matched_source_fields") Long matchedSourceFields,
        @com.fasterxml.jackson.annotation.JsonAlias("original_tables") Long originalTables,
        @com.fasterxml.jackson.annotation.JsonAlias("pending_fields") Long pendingFields,
        @com.fasterxml.jackson.annotation.JsonAlias("pending_reasons") Map<String, Long> pendingReasons,
        @com.fasterxml.jackson.annotation.JsonAlias("pending_source_tables") Long pendingSourceTables
) { }
