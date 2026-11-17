package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 单条湖表映射响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageTableMappingDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("source_application") String sourceApplication,
        @com.fasterxml.jackson.annotation.JsonAlias("target_application") String targetApplication,
        Boolean changed,
        @com.fasterxml.jackson.annotation.JsonAlias("mapped_source_count") Long mappedSourceCount,
        List<String> sheets,
        String source,
        String target
) { }
