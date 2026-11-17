package com.icbc.val.api.lineage.dto;

import java.util.List;
import java.util.Map;

public record LineageMetadataDTO(boolean enabled, long version, String fingerprint,
        Map<String, List<String>> applications, List<Map<String, String>> issues,
        @com.fasterxml.jackson.annotation.JsonAlias("table_count") long tableCount, @com.fasterxml.jackson.annotation.JsonAlias("column_count") long columnCount,
        @com.fasterxml.jackson.annotation.JsonAlias("unbound_mapping_count") long unboundMappingCount,
        @com.fasterxml.jackson.annotation.JsonAlias("legacy_document_count") long legacyDocumentCount) { }
