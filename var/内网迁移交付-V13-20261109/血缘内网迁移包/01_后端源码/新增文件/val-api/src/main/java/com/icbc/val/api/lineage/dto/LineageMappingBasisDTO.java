package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 湖表映射依据响应；历史下划线输入名通过别名兼容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingBasisDTO(
        @com.fasterxml.jackson.annotation.JsonAlias("configuration_fingerprint") String configurationFingerprint,
        @JsonProperty("fingerprint") String fingerprint,
        @JsonProperty("rows") List<LineageMappingBasisRowDTO> rows,
        @JsonProperty("rule") String rule,
        @com.fasterxml.jackson.annotation.JsonAlias("storage_source") String storageSource,
        @JsonProperty("workbook") String workbook
) { }
