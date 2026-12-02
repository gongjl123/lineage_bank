package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 业务标签筛选状态响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessFilterDTO(
        @JsonAlias("constrained_targets") List<String> constrainedTargets,
        @JsonAlias("max_proven_hops") Long maxProvenHops,
        String mode,
        List<LineageBusinessProofDTO> proofs,
        String reason,
        String status
) { }
