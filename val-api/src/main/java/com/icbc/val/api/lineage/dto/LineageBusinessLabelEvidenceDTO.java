package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 业务标签判定依据响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessLabelEvidenceDTO(
        String document,
        List<String> issues,
        String kind,
        List<LineageBusinessLabelDTO> labels,
        String method,
        String path,
        @JsonAlias("raw_key") String rawKey,
        @JsonAlias("raw_value") String rawValue,
        @JsonAlias("source_count") Long sourceCount,
        @JsonAlias("source_path") String sourcePath,
        String status,
        String target
) { }
