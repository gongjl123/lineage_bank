package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.icbc.val.common.PlainPage;
import java.util.Map;

/** 业务加工依据分页响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessEvidenceDTO(
        PlainPage<LineageBusinessLabelEvidenceDTO> page,
        String root,
        @JsonAlias("status_counts") Map<String, Long> statusCounts
) {
}
