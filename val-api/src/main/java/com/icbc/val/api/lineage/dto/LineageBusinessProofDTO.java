package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 业务归属证明响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageBusinessProofDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("derivation_index") Long derivationIndex,
        String document,
        @com.fasterxml.jackson.annotation.JsonAlias("label_field") String labelField,
        String middle,
        @com.fasterxml.jackson.annotation.JsonAlias("original_middle") String originalMiddle,
        String path,
        String root,
        @com.fasterxml.jackson.annotation.JsonAlias("selected_paths") List<String> selectedPaths,
        @com.fasterxml.jackson.annotation.JsonAlias("upstream_derivation_index") Long upstreamDerivationIndex,
        @com.fasterxml.jackson.annotation.JsonAlias("upstream_document") String upstreamDocument
) { }
