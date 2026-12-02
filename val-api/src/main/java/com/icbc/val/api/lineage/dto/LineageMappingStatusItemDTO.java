package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 单条映射状态响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingStatusItemDTO(
        @JsonAlias("business_table") String businessTable,
        String message,
        @JsonAlias("node_id") String nodeId,
        @JsonAlias("original_id") String originalId,
        String reason,
        List<String> sheets,
        String source,
        String target
) { }
