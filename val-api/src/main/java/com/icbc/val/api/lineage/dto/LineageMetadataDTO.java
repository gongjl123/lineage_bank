package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.util.List;
import java.util.Map;

public record LineageMetadataDTO(boolean enabled, long version, String fingerprint,
        Map<String, List<String>> applications, List<Map<String, String>> issues,
        @JsonAlias("table_count") long tableCount, @JsonAlias("column_count") long columnCount,
        @JsonAlias("unbound_mapping_count") long unboundMappingCount,
        @JsonAlias("legacy_document_count") long legacyDocumentCount) { }
