package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/** 映射连通性统计响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingConnectivityDTO(
        @JsonAlias("business_tables") Long businessTables,
        @JsonAlias("grouped_tables") Long groupedTables,
        @JsonAlias("matched_source_fields") Long matchedSourceFields,
        @JsonAlias("original_tables") Long originalTables,
        @JsonAlias("pending_fields") Long pendingFields,
        @JsonAlias("pending_reasons") Map<String, Long> pendingReasons,
        @JsonAlias("pending_source_tables") Long pendingSourceTables
) { }
